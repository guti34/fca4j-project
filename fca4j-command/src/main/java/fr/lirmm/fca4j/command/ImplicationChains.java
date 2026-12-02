/*
 * Copyright (c) 2026 LIRMM — BSD 3-Clause License
 * See LICENSE file in the project root for full license text.
 */
package fr.lirmm.fca4j.command;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import org.apache.commons.cli.CommandLine;
import org.apache.commons.cli.Option;

import au.com.bytecode.opencsv.CSVReader;
import fr.lirmm.fca4j.algo.ImplicationFates;
import fr.lirmm.fca4j.algo.ImplicationFates.After;
import fr.lirmm.fca4j.algo.ImplicationFates.Before;
import fr.lirmm.fca4j.algo.ImplicationFates.Fate;
import fr.lirmm.fca4j.algo.ImplicationFates.Kind;
import fr.lirmm.fca4j.algo.ImplicationFates.Transition;
import fr.lirmm.fca4j.algo.LinCbO;
import fr.lirmm.fca4j.cli.io.CXTReader;
import fr.lirmm.fca4j.cli.io.RuleExporter;
import fr.lirmm.fca4j.cli.io.RuleExporters;
import fr.lirmm.fca4j.core.BinaryContext;
import fr.lirmm.fca4j.core.IBinaryContext;
import fr.lirmm.fca4j.core.Implication;
import fr.lirmm.fca4j.iset.ISet;
import fr.lirmm.fca4j.iset.ISetContext;
import fr.lirmm.fca4j.util.Chrono;

/**
 * Commande {@code dg_chains} : suit la base de Duquenne-Guigues quand les
 * attributs d'un contexte sont ajoutés lot par lot, et produit pour chaque
 * ajout le devenir des implications (Pid, Pex, Cov, Dis, New_*) et le graphe
 * des relations entre implications (arcs inh, cov, spl) — working document
 * « Implication Chains ».
 *
 * <p>Les bases aux frontières de lots sont calculées en une passe par
 * {@code DGBasis_AttributeIncremental} ; la classification est celle de
 * {@link ImplicationFates}.
 *
 * <p>Lots, deux façons de les donner :
 * <ul>
 * <li>{@code -lots FILE}, au format texte : une ligne {@code Nom = regex}
 * (regex Java cherchée dans le nom d'attribut), {@code #} commente ;
 * plusieurs lignes de même nom forment un lot ; lots dans l'ordre de première
 * apparition, le premier est la base ; un attribut va à la première ligne qui
 * le reconnaît ; le nom {@code -} écarte ;</li>
 * <li>{@code -lots FILE}, au format CSV (extension {@code .csv}, séparateur
 * {@code ,} ou {@code ;}) : une colonne {@code lot} et une colonne
 * {@code index} (numéro d'attribut, à partir de 0) ou {@code attribute} (nom)
 * ; les lots {@code -} ou commençant par {@code excluded} sont écartés ;</li>
 * <li>{@code -contexts F1,F2,...} : la série des contextes précédents (par
 * exemple les contextes ProtSystem étendus par ACR sur RCFT1, RCFT2, ...), le
 * contexte en argument étant le dernier de la série. Les objets sont appariés
 * par leur nom ; un attribut du dernier contexte va au lot du premier contexte
 * de la série qui a un attribut de même extension. La commande vérifie que
 * chaque contexte est la restriction du suivant à ses attributs (mêmes
 * extensions, avec leurs répétitions) : sinon le passage d'un contexte au
 * suivant n'est pas un ajout d'attributs et la commande s'arrête. Les lots
 * portent le nom des fichiers, ou ceux de {@code -order}.</li>
 * </ul>
 * Les attributs non affectés sont ignorés et signalés. L'option {@code -order}
 * fixe explicitement l'ordre des lots (utile avec un CSV, où l'ordre de
 * première apparition suit les numéros d'attributs).
 *
 * <p>Sorties, dans le dossier résultat :
 * <ul>
 * <li>{@code lots.csv} : l'affectation effectivement utilisée ;</li>
 * <li>{@code counts.csv} : par ajout de lot, |B0|, |B1| et le nombre
 * d'implications par devenir et par sorte de nouvelle, support nul / support
 * positif, avec les sous-cas PID_UNCHANGED (force(P) = ∅ : règle inchangée),
 * PID_ENRICHED, PEX_FULL (S = force(P)) et PEX_PARTIAL (S ⊊ force(P)), et un
 * exemple par catégorie ;</li>
 * <li>{@code signatures.csv} : par ajout de lot, le nombre d'arcs de chaque
 * signature (devenir de la source, arc, sorte de la cible), tous arcs et arcs
 * principaux, avec un exemple ; les signatures exclues
 * par définition (spl hors Dis, inh et cov depuis Dis) ne sont pas listées,
 * les autres le sont même à zéro ;</li>
 * <li>{@code nodes.csv} : les implications de chaque base (S0 = base, Sk après
 * le k-ième lot) de support au moins {@code -graphSupport}, avec support,
 * devenir à l'étape suivante (et ensemble absorbé pour Pex), sorte à l'étape
 * où elle apparaît et sous-cas du devenir ;</li>
 * <li>{@code edges.csv}, {@code chains.graphml} : arcs entre ces implications
 * d'une étape à la suivante ; {@code PRINCIPAL} (défaut) : vers l'implication
 * héritée pour Pid/Pex, vers les couvrantes de contenu minimal pour Cov, vers
 * l'hyper-arc spl pour Dis ; {@code ALL} : tous les arcs inh et cov de la
 * définition 10, plus spl ;</li>
 * <li>{@code fates.txt} : le détail de chaque transition ;</li>
 * <li>{@code bases/Sk_<lot>.txt} (option {@code -bases}) : chaque base ;</li>
 * <li>avec {@code -rules F1,F2,...} (un fichier de règles par étape, format
 * TXT de fca4j) : chaque implication exportée est repérée par son numéro dans
 * le fichier de son étape (colonnes {@code rule_ref}, {@code example_ref},
 * forme « DGB2 #718 ») ;</li>
 * <li>avec {@code -contexts} : {@code attribute_map.csv} (nom de chaque
 * attribut dans chaque contexte de la série) et {@code contexts_check.csv}
 * (contrôle de la série ; avec {@code -checkBases}, base de chaque contexte
 * calculée par LinCbO et comparée à celle du suivi incrémental).</li>
 * </ul>
 *
 * <p>Choix des exemples : on préfère une implication qui relie au moins deux
 * relations (préfixe du nom d'attribut avant la première parenthèse, par
 * exemple {@code exist_controls}), car une implication interne à une relation
 * est déterminée par le treillis cible ; puis le support le plus fort ; puis la
 * plus courte. Pour un arc, source et cible doivent toutes deux relier deux
 * relations. La colonne {@code example_cross_relation} dit si l'exemple retenu
 * remplit ce critère.
 */
public class ImplicationChains extends Command {

	/** Nom de lot réservé aux attributs écartés. */
	private static final String IGNORE = "-";

	/** Lot des attributs d'extension vide ou pleine écartés. */
	private static final String TRIVIAL = "excluded (empty or full extent)";

	/** Type d'arcs exportés. */
	public enum ArcSet {
		PRINCIPAL, ALL
	}

	protected File inputFile;
	protected File lotsFile;
	protected List<File> contextFiles;
	protected File resultFolder;
	protected ContextFormat inputFormat;
	protected IBinaryContext ctx;
	protected boolean fast = true;
	protected boolean keepTrivial = false;
	protected boolean writeBases = false;
	protected boolean checkBases = false;
	protected boolean indices = false;
	protected int minCover = 0;
	protected int graphSupport = 1;
	protected ArcSet arcSet = ArcSet.PRINCIPAL;
	protected List<String> lotOrder;

	/** Option -rules : fichiers de règles (format TXT de fca4j), un par étape. */
	protected List<File> ruleFiles;

	/** Mode -contexts : la série (le dernier = ctx) et l'appariement des attributs. */
	private List<IBinaryContext> series;
	/** toFinal.get(k)[a] = attribut du dernier contexte apparié à l'attribut a du contexte k. */
	private List<int[]> toFinal;
	/** Option -rules : par étape, prémisse → numéro de la règle dans le fichier de l'étape (« DGB2 #718 »). */
	private List<Map<String, String>> ruleRefs;
	/** Cache : l'implication relie-t-elle au moins deux relations ? */
	private final Map<Implication, Boolean> crossCache = new IdentityHashMap<>();

	public ImplicationChains(ISetContext setContext) {
		super("dg_chains",
				"follow the Duquenne-Guigues basis when attributes are added lot by lot: fates of implications and chains",
				setContext);
	}

	@Override
	void createOptions() {
		options.addOption(Option.builder("lots")
				.desc("lots of attributes, in the order they are added (the first one is the base):\n"
						+ "* text file, one 'Name = regex' line per pattern ('-' excludes)\n"
						+ "* CSV file with columns 'lot' and 'index' (or 'attribute')")
				.hasArg().argName("LOTS-FILE").build());
		options.addOption(Option.builder("contexts")
				.desc("instead of -lots: the previous contexts of the series, comma separated, in order (the first one is "
						+ "the base), the input context being the last one; objects are matched by name and each attribute "
						+ "goes to the lot of the first context having an attribute with the same extent")
				.hasArg().argName("CTX1,CTX2,...").build());
		options.addOption(Option.builder("order")
				.desc("order of the lots, comma separated (the first one is the base); "
						+ "by default the order of first appearance in the lots file; "
						+ "with -contexts, the names of the lots (one per context, the input context last)")
				.hasArg().argName("LOT1,LOT2,...").build());
		options.addOption(Option.builder("minCover")
				.desc("minimal support of a covering implication (Cov/Dis and cov arcs), 0 by default; "
						+ "1 = implications of null support cover nothing")
				.hasArg().argName("N").build());
		options.addOption(Option.builder("graphSupport")
				.desc("minimal support of the implications exported in the graph and counted in signatures, "
						+ "1 by default (0 = all)")
				.hasArg().argName("N").build());
		options.addOption(Option.builder("arcs")
				.desc("arcs exported in the graph:\n* PRINCIPAL (default)\n* ALL (every inh and cov arc)").hasArg()
				.argName("ARCS").build());
		options.addOption(Option.builder("keepTrivial")
				.desc("keep attributes with an empty or full extent (dropped by default)").build());
		options.addOption(Option.builder("noFast")
				.desc("reference version of the incremental algorithm (no shortcuts, no lazy saturation)").build());
		options.addOption(Option.builder("bases").desc("also write the basis after each lot").build());
		options.addOption(Option.builder("checkBases")
				.desc("with -contexts: compute the basis of each context of the series with LinCbO and compare it "
						+ "with the incremental one")
				.build());
		options.addOption(Option.builder("rules")
				.desc("rule files (fca4j TXT format '<support> premise => conclusion'), one per step, comma separated, "
						+ "in the order of the lots (with -contexts: one per context, the input context last); "
						+ "each exported implication is referenced by its number in the file of its step")
				.hasArg().argName("RULES1,RULES2,...").build());
		options.addOption(Option.builder("indices")
				.desc("write attributes as #index in fates.txt (useful for long relational attribute names)").build());
		declareContextFormat("i", "INPUT-FORMAT");
		declareImplementation(true);
		declareCommon();
	}

	@Override
	public void checkOptions(CommandLine line) throws Exception {
		List<String> args = line.getArgList();
		for (String arg : args) {
			if (name().equalsIgnoreCase(arg)) {
				args.remove(arg);
				break;
			}
		}
		if (args.size() < 1)
			throw new Exception("input file missing");
		inputFile = new File(args.get(0));
		if (!inputFile.exists())
			throw new Exception("the specified input file path is not found: " + args.get(0));
		inputFormat = checkContextFormat(line, args.get(0), "i");
		if (inputFormat == null)
			throw new Exception("unknown input format for " + args.get(0));
		if (args.size() < 2)
			throw new Exception("result folder missing");
		resultFolder = new File(args.get(1));
		if (!resultFolder.exists() && !resultFolder.mkdirs())
			throw new Exception("folder " + resultFolder + " cannot be created");
		if (!resultFolder.isDirectory())
			throw new Exception("path " + resultFolder + " is not a directory");
		if (line.hasOption("lots") == line.hasOption("contexts"))
			throw new Exception("exactly one of the options -lots and -contexts is required");
		if (line.hasOption("lots")) {
			lotsFile = new File(line.getOptionValue("lots"));
			if (!lotsFile.exists())
				throw new Exception("lots file not found: " + lotsFile);
		} else {
			contextFiles = new ArrayList<>();
			for (String n : line.getOptionValue("contexts").split(",")) {
				if (n.trim().isEmpty())
					continue;
				File f = new File(n.trim());
				if (!f.exists())
					throw new Exception("context file not found: " + f);
				if (suggestContextFormat(f.getName()) == null)
					throw new Exception("unknown context format for " + f);
				contextFiles.add(f);
			}
			// tolère que le contexte en argument soit aussi cité en dernier
			if (!contextFiles.isEmpty() && contextFiles.get(contextFiles.size() - 1).getCanonicalFile()
					.equals(inputFile.getCanonicalFile()))
				contextFiles.remove(contextFiles.size() - 1);
			if (contextFiles.isEmpty())
				throw new Exception("-contexts needs at least one context before the input context");
		}
		if (line.hasOption("order")) {
			lotOrder = new ArrayList<>();
			for (String n : line.getOptionValue("order").split(","))
				if (!n.trim().isEmpty())
					lotOrder.add(n.trim());
			if (contextFiles != null && lotOrder.size() != contextFiles.size() + 1)
				throw new Exception("with -contexts, -order needs one name per context (" + (contextFiles.size() + 1)
						+ ", the input context last)");
		}
		if (line.hasOption("minCover"))
			minCover = Integer.parseInt(line.getOptionValue("minCover"));
		if (line.hasOption("graphSupport"))
			graphSupport = Integer.parseInt(line.getOptionValue("graphSupport"));
		if (line.hasOption("arcs")) {
			try {
				arcSet = ArcSet.valueOf(line.getOptionValue("arcs").toUpperCase());
			} catch (IllegalArgumentException e) {
				throw new Exception("unknown arc set: " + line.getOptionValue("arcs"));
			}
		}
		keepTrivial = line.hasOption("keepTrivial");
		fast = !line.hasOption("noFast");
		writeBases = line.hasOption("bases");
		checkBases = line.hasOption("checkBases");
		if (checkBases && contextFiles == null)
			throw new Exception("-checkBases needs -contexts");
		indices = line.hasOption("indices");
		if (line.hasOption("rules")) {
			ruleFiles = new ArrayList<>();
			for (String n : line.getOptionValue("rules").split(",")) {
				if (n.trim().isEmpty())
					continue;
				File f = new File(n.trim());
				if (!f.exists())
					throw new Exception("rule file not found: " + f);
				ruleFiles.add(f);
			}
		}
		checkImplementation(line);
		checkSeparator(line);
		checkVerbose(line);
	}

	/** CXT lu en UTF-8 (noms d'attributs ACR), autres formats comme d'habitude. */
	private IBinaryContext read(File f, ContextFormat format) throws Exception {
		if (format == ContextFormat.CXT) {
			try (BufferedReader r = new BufferedReader(
					new InputStreamReader(new FileInputStream(f), StandardCharsets.UTF_8))) {
				return CXTReader.read(r, factory);
			}
		}
		return readContext(format, f);
	}

	private static String clean(String s) {
		return s.replace("﻿", "").trim();
	}

	private static String baseName(File f) {
		String n = f.getName();
		int dot = n.lastIndexOf('.');
		return dot > 0 ? n.substring(0, dot) : n;
	}

	/**
	 * Affectation des attributs aux lots.
	 *
	 * @return lots ordonnés : nom → numéros d'attributs
	 */
	private LinkedHashMap<String, List<Integer>> readLots(List<String> report) throws Exception {
		int nAttr = ctx.getAttributeCount(), nObj = ctx.getObjectCount();
		String[] lotOf = new String[nAttr];
		List<String> order = new ArrayList<>();
		if (contextFiles != null) {
			order = lotsFromContexts(lotOf, report);
		} else if (lotsFile.getName().toLowerCase().endsWith(".csv")) {
			List<String> lines = Files.readAllLines(lotsFile.toPath(), StandardCharsets.UTF_8);
			char sep = (!lines.isEmpty() && lines.get(0).indexOf(';') >= 0) ? ';' : ',';
			Map<String, Integer> byName = new HashMap<>();
			for (int a = 0; a < nAttr; a++)
				byName.put(clean(ctx.getAttributeName(a)), a);
			List<String[]> rows;
			CSVReader r = new CSVReader(new InputStreamReader(new FileInputStream(lotsFile), StandardCharsets.UTF_8),
					sep);
			try {
				rows = r.readAll();
			} finally {
				r.close();
			}
			if (rows.isEmpty())
				throw new Exception("empty lots file");
			int cLot = -1, cIdx = -1, cName = -1;
			String[] h = rows.get(0);
			for (int i = 0; i < h.length; i++) {
				String c = clean(h[i]).toLowerCase();
				if (c.equals("lot"))
					cLot = i;
				else if (c.equals("index"))
					cIdx = i;
				else if (c.equals("attribute"))
					cName = i;
			}
			if (cLot < 0 || (cIdx < 0 && cName < 0))
				throw new Exception("lots CSV needs a 'lot' column and an 'index' or 'attribute' column");
			for (int k = 1; k < rows.size(); k++) {
				String[] row = rows.get(k);
				if (row.length <= cLot)
					continue;
				String lot = clean(row[cLot]);
				Integer a = cIdx >= 0 && row.length > cIdx && !clean(row[cIdx]).isEmpty()
						? Integer.valueOf(clean(row[cIdx]))
						: (cName >= 0 && row.length > cName ? byName.get(clean(row[cName])) : null);
				if (a == null || a < 0 || a >= nAttr)
					throw new Exception("unknown attribute in lots file, line " + (k + 1));
				if (lot.isEmpty() || lot.equals(IGNORE) || lot.toLowerCase().startsWith("excluded"))
					lot = IGNORE;
				else if (!order.contains(lot))
					order.add(lot);
				lotOf[a] = lot;
			}
		} else {
			List<String> names = new ArrayList<>();
			List<Pattern> patterns = new ArrayList<>();
			for (String line : Files.readAllLines(lotsFile.toPath(), StandardCharsets.UTF_8)) {
				line = line.trim();
				if (line.isEmpty() || line.startsWith("#"))
					continue;
				int eq = line.indexOf('=');
				if (eq < 0)
					throw new Exception("bad lot line: " + line);
				String n = line.substring(0, eq).trim();
				names.add(n);
				patterns.add(Pattern.compile(line.substring(eq + 1).trim()));
				if (!n.equals(IGNORE) && !order.contains(n))
					order.add(n);
			}
			for (int a = 0; a < nAttr; a++) {
				String name = clean(ctx.getAttributeName(a));
				for (int l = 0; l < patterns.size(); l++) {
					if (patterns.get(l).matcher(name).find()) {
						lotOf[a] = names.get(l);
						break;
					}
				}
			}
		}
		if (lotOrder != null && contextFiles == null) {
			for (String n : order)
				if (!lotOrder.contains(n))
					throw new Exception("lot " + n + " is missing from -order");
			for (String n : lotOrder)
				if (!order.contains(n))
					throw new Exception("lot " + n + " of -order is not defined in the lots file");
			order = lotOrder;
		}
		if (order.size() < 2)
			throw new Exception("at least two lots are needed (a base and one added lot)");
		LinkedHashMap<String, List<Integer>> lots = new LinkedHashMap<>();
		for (String n : order)
			lots.put(n, new ArrayList<>());
		int trivial = 0, ignored = 0, unmatched = 0;
		try (PrintWriter w = new PrintWriter(new File(resultFolder, "lots.csv"), "UTF-8")) {
			w.println("index,attribute,support,lot");
			for (int a = 0; a < nAttr; a++) {
				int e = ctx.getExtent(a).cardinality();
				String lot;
				if (!keepTrivial && (e == 0 || e == nObj)) {
					lot = TRIVIAL;
					trivial++;
				} else if (lotOf[a] == null) {
					lot = "unmatched";
					unmatched++;
				} else if (lotOf[a].equals(IGNORE)) {
					lot = "excluded";
					ignored++;
				} else {
					lot = lotOf[a];
					lots.get(lot).add(a);
				}
				w.println(a + "," + csv(clean(ctx.getAttributeName(a))) + "," + e + "," + csv(lot));
			}
		}
		report.add("attributes: " + nAttr + " (trivial dropped " + trivial + ", excluded " + ignored + ", unmatched "
				+ unmatched + ")");
		for (Map.Entry<String, List<Integer>> e : lots.entrySet())
			report.add("lot " + e.getKey() + ": " + e.getValue().size() + " attributes");
		return lots;
	}

	/** Extension d'un attribut, exprimée en numéros d'objets du dernier contexte. */
	private static String extentKey(IBinaryContext c, int a, int[] objToFinal) {
		int[] e = new int[c.getExtent(a).cardinality()];
		int i = 0;
		for (Iterator<Integer> it = c.getExtent(a).iterator(); it.hasNext();)
			e[i++] = objToFinal[it.next()];
		Arrays.sort(e);
		return Arrays.toString(e);
	}

	/**
	 * Mode -contexts : lit la série, apparie objets (par nom) et attributs (par
	 * extension), vérifie que chaque contexte est la restriction du suivant et
	 * affecte chaque attribut du dernier contexte au lot du premier contexte où il
	 * apparaît.
	 *
	 * @return les noms de lots, dans l'ordre
	 */
	private List<String> lotsFromContexts(String[] lotOf, List<String> report) throws Exception {
		int nObj = ctx.getObjectCount(), nAttr = ctx.getAttributeCount();
		series = new ArrayList<>();
		List<String> lotNames = new ArrayList<>();
		for (File f : contextFiles) {
			series.add(read(f, suggestContextFormat(f.getName())));
			lotNames.add(baseName(f));
		}
		series.add(ctx);
		lotNames.add(baseName(inputFile));
		if (lotOrder != null)
			lotNames = new ArrayList<>(lotOrder);
		for (int k = 0; k < lotNames.size(); k++)
			for (int l = 0; l < k; l++)
				if (lotNames.get(k).equals(lotNames.get(l)))
					throw new Exception("two contexts of the series have the same name " + lotNames.get(k)
							+ ", use -order to name the lots");
		int n = series.size();
		List<File> files = new ArrayList<>(contextFiles);
		files.add(inputFile);

		// objets
		Map<String, Integer> objIndex = new HashMap<>();
		for (int o = 0; o < nObj; o++)
			if (objIndex.put(clean(ctx.getObjectName(o)), o) != null)
				throw new Exception("duplicate object name in " + inputFile + ": " + ctx.getObjectName(o));
		List<int[]> objMaps = new ArrayList<>();
		for (int k = 0; k < n; k++) {
			IBinaryContext c = series.get(k);
			if (c.getObjectCount() != nObj)
				throw new Exception(files.get(k) + " has " + c.getObjectCount() + " objects, " + inputFile + " has "
						+ nObj);
			int[] m = new int[nObj];
			boolean[] seen = new boolean[nObj];
			for (int o = 0; o < nObj; o++) {
				Integer f = objIndex.get(clean(c.getObjectName(o)));
				if (f == null)
					throw new Exception("object " + c.getObjectName(o) + " of " + files.get(k) + " is not in "
							+ inputFile);
				if (seen[f])
					throw new Exception("duplicate object name in " + files.get(k) + ": " + c.getObjectName(o));
				seen[f] = true;
				m[o] = f;
			}
			objMaps.add(m);
		}

		// attributs regroupés par extension, dans chaque contexte
		List<Map<String, List<Integer>>> byKey = new ArrayList<>();
		for (int k = 0; k < n; k++) {
			IBinaryContext c = series.get(k);
			Map<String, List<Integer>> m = new LinkedHashMap<>();
			for (int a = 0; a < c.getAttributeCount(); a++)
				m.computeIfAbsent(extentKey(c, a, objMaps.get(k)), x -> new ArrayList<>()).add(a);
			byKey.add(m);
		}

		// contrôle : chaque extension (avec sa multiplicité) persiste d'un contexte au suivant
		List<String> violations = new ArrayList<>();
		for (int k = 0; k + 1 < n; k++) {
			for (Map.Entry<String, List<Integer>> e : byKey.get(k).entrySet()) {
				List<Integer> next = byKey.get(k + 1).get(e.getKey());
				int have = next == null ? 0 : next.size();
				if (have < e.getValue().size())
					for (int i = have; i < e.getValue().size(); i++)
						violations.add(lotNames.get(k) + "," + lotNames.get(k + 1) + ","
								+ csv(clean(series.get(k).getAttributeName(e.getValue().get(i)))) + ","
								+ series.get(k).getExtent(e.getValue().get(i)).cardinality());
			}
		}

		// appariement : pour chaque extension, les attributs du dernier contexte sont
		// rangés en mettant d'abord ceux dont le nom apparaît le plus tôt dans la série
		int[] firstLot = new int[nAttr];
		toFinal = new ArrayList<>();
		for (int k = 0; k < n; k++) {
			int[] t = new int[series.get(k).getAttributeCount()];
			Arrays.fill(t, -1);
			toFinal.add(t);
		}
		for (Map.Entry<String, List<Integer>> e : byKey.get(n - 1).entrySet()) {
			List<Integer> fin = new ArrayList<>(e.getValue());
			int[] rank = new int[nAttr];
			for (int a : fin) {
				rank[a] = n - 1;
				String na = clean(ctx.getAttributeName(a));
				for (int k = 0; k < n - 1 && rank[a] == n - 1; k++) {
					List<Integer> l = byKey.get(k).get(e.getKey());
					if (l != null)
						for (int b : l)
							if (clean(series.get(k).getAttributeName(b)).equals(na)) {
								rank[a] = k;
								break;
							}
				}
			}
			fin.sort((x, y) -> rank[x] != rank[y] ? Integer.compare(rank[x], rank[y]) : Integer.compare(x, y));
			// lot : premier contexte dont la multiplicité couvre la position
			for (int i = 0; i < fin.size(); i++) {
				int k = 0;
				while (k < n - 1) {
					List<Integer> l = byKey.get(k).get(e.getKey());
					if (l != null && l.size() > i)
						break;
					k++;
				}
				firstLot[fin.get(i)] = k;
			}
			// noms : appariement par nom identique d'abord, puis dans l'ordre
			for (int k = 0; k < n; k++) {
				List<Integer> l = byKey.get(k).get(e.getKey());
				if (l == null)
					continue;
				List<Integer> free = new ArrayList<>();
				for (int a : fin)
					if (firstLot[a] <= k)
						free.add(a);
				List<Integer> rest = new ArrayList<>();
				for (int b : l) {
					String nb = clean(series.get(k).getAttributeName(b));
					Integer match = null;
					for (int a : free)
						if (clean(ctx.getAttributeName(a)).equals(nb)) {
							match = a;
							break;
						}
					if (match != null) {
						toFinal.get(k)[b] = match;
						free.remove(match);
					} else
						rest.add(b);
				}
				for (int i = 0; i < rest.size() && i < free.size(); i++)
					toFinal.get(k)[rest.get(i)] = free.get(i);
			}
		}

		try (PrintWriter w = new PrintWriter(new File(resultFolder, "attribute_map.csv"), "UTF-8")) {
			StringBuilder h = new StringBuilder("index,attribute,support,first_context");
			for (String l : lotNames)
				h.append(',').append(csv(l));
			w.println(h);
			String[][] nameIn = new String[n][nAttr];
			for (int k = 0; k < n; k++)
				for (int b = 0; b < toFinal.get(k).length; b++)
					if (toFinal.get(k)[b] >= 0)
						nameIn[k][toFinal.get(k)[b]] = clean(series.get(k).getAttributeName(b));
			for (int a = 0; a < nAttr; a++) {
				StringBuilder sb = new StringBuilder();
				sb.append(a).append(',').append(csv(clean(ctx.getAttributeName(a)))).append(',')
						.append(ctx.getExtent(a).cardinality()).append(',').append(csv(lotNames.get(firstLot[a])));
				for (int k = 0; k < n; k++)
					sb.append(',').append(nameIn[k][a] == null ? "" : csv(nameIn[k][a]));
				w.println(sb);
			}
		}
		if (!violations.isEmpty()) {
			try (PrintWriter w = new PrintWriter(new File(resultFolder, "contexts_check.csv"), "UTF-8")) {
				w.println("context,next_context,attribute_without_counterpart,support");
				for (String v : violations)
					w.println(v);
			}
			throw new Exception(violations.size() + " attribute(s) of a context have no attribute with the same extent "
					+ "in the next context: the series is not an addition of attributes (see "
					+ new File(resultFolder, "contexts_check.csv") + ")");
		}
		for (int a = 0; a < nAttr; a++)
			lotOf[a] = lotNames.get(firstLot[a]);
		report.add("series of " + n + " contexts checked: each one is the restriction of the next one");
		return lotNames;
	}

	private static String csv(String s) {
		return "\"" + s.replace("\"", "\"\"") + "\"";
	}

	private static String key(ISet s) {
		return s.toList(Integer::compare).toString();
	}

	private String names(ISet s) {
		StringBuilder sb = new StringBuilder("{");
		for (Integer a : s.toList(Integer::compare)) {
			if (sb.length() > 1)
				sb.append(" ; ");
			sb.append(clean(ctx.getAttributeName(a)));
		}
		return sb.append('}').toString();
	}

	private String text(Implication r) {
		return names(r.getPremise()) + " => " + names(r.getConclusion()) + " (" + r.getSupportSize() + ")";
	}

	/**
	 * Relation d'un attribut relationnel ACR : le préfixe avant la première
	 * parenthèse ({@code exist_controls}, {@code exist_uses}, ...) ; pour un
	 * attribut ordinaire, l'attribut lui-même.
	 */
	private static String relation(String name) {
		int p = name.indexOf('(');
		return p > 0 ? name.substring(0, p) : name;
	}

	/**
	 * L'implication relie-t-elle au moins deux relations ? Une implication interne
	 * à une relation est déterminée par le treillis cible (schéma) et intéresse
	 * peu l'expert.
	 */
	private boolean cross(Implication r) {
		return crossCache.computeIfAbsent(r, x -> {
			HashSet<String> rel = new HashSet<>();
			for (Iterator<Integer> it = x.getPremise().iterator(); it.hasNext();)
				rel.add(relation(clean(ctx.getAttributeName(it.next()))));
			for (Iterator<Integer> it = x.getConclusion().iterator(); it.hasNext();)
				rel.add(relation(clean(ctx.getAttributeName(it.next()))));
			return rel.size() >= 2;
		});
	}

	/**
	 * Ordre de préférence des exemples : d'abord une implication qui relie au
	 * moins deux relations, puis le support le plus fort, puis la plus courte.
	 *
	 * @return vrai si r est préférable à r0
	 */
	private boolean preferred(Implication r, Implication r0) {
		if (r0 == null)
			return true;
		boolean c = cross(r), c0 = cross(r0);
		if (c != c0)
			return c;
		if (r.getSupportSize() != r0.getSupportSize())
			return r.getSupportSize() > r0.getSupportSize();
		return size(r) < size(r0);
	}

	private static int size(Implication r) {
		return r.getPremise().cardinality() + r.getConclusion().cardinality();
	}

	/** Numéro de l'implication dans le fichier de règles de l'étape s (option -rules), sinon "". */
	private String ref(int s, Implication r) {
		if (ruleRefs == null)
			return "";
		String x = ruleRefs.get(s).get(key(r.getPremise()));
		return x == null ? "" : x;
	}

	/** Découpe une liste d'attributs séparés par des virgules hors parenthèses. */
	private static List<String> splitNames(String s) {
		List<String> out = new ArrayList<>();
		int depth = 0;
		StringBuilder cur = new StringBuilder();
		for (char ch : s.toCharArray()) {
			if (ch == '(')
				depth++;
			else if (ch == ')')
				depth--;
			if (ch == ',' && depth == 0) {
				if (cur.toString().trim().length() > 0)
					out.add(cur.toString().trim());
				cur.setLength(0);
			} else
				cur.append(ch);
		}
		if (cur.toString().trim().length() > 0)
			out.add(cur.toString().trim());
		return out;
	}

	/**
	 * Option -rules : lit le fichier de règles de chaque étape et associe chaque
	 * prémisse de support positif, traduite dans le dernier contexte (attributs
	 * écartés retirés), à son numéro dans le fichier.
	 */
	private void loadRuleRefs(List<Transition> tr, List<String> lotNames, Map<String, List<Integer>> lots)
			throws Exception {
		int steps = tr.size() + 1, nAttr = ctx.getAttributeCount();
		if (ruleFiles.size() != steps)
			throw new Exception("-rules needs one rule file per step (" + steps + "), " + ruleFiles.size() + " given");
		boolean[] followed = new boolean[nAttr];
		for (List<Integer> l : lots.values())
			for (int a : l)
				followed[a] = true;
		Map<String, Integer> finalByName = new HashMap<>();
		for (int a = 0; a < nAttr; a++)
			finalByName.put(clean(ctx.getAttributeName(a)), a);
		ruleRefs = new ArrayList<>();
		for (int s = 0; s < steps; s++) {
			Map<String, Integer> byName = finalByName;
			if (series != null) {
				byName = new HashMap<>();
				IBinaryContext c = series.get(s);
				for (int b = 0; b < c.getAttributeCount(); b++)
					if (toFinal.get(s)[b] >= 0)
						byName.put(clean(c.getAttributeName(b)), toFinal.get(s)[b]);
			}
			Map<String, String> refs = new HashMap<>();
			int n = 0, unknown = 0;
			for (String line : Files.readAllLines(ruleFiles.get(s).toPath(), StandardCharsets.UTF_8)) {
				line = clean(line);
				int arrow = line.indexOf("=>");
				if (arrow < 0)
					continue;
				n++;
				String left = line.substring(0, arrow).trim();
				int support = -1;
				if (left.startsWith("<")) {
					int end = left.indexOf('>');
					support = Integer.parseInt(left.substring(1, end).trim());
					left = left.substring(end + 1).trim();
				}
				if (support == 0)
					continue;
				List<Integer> p = new ArrayList<>();
				boolean ok = true;
				for (String name : splitNames(left)) {
					Integer a = byName.get(name);
					if (a == null) {
						ok = false;
						break;
					}
					if (followed[a])
						p.add(a);
				}
				if (!ok) {
					unknown++;
					continue;
				}
				p.sort(Integer::compare);
				refs.putIfAbsent(p.toString(), lotNames.get(s) + " #" + n);
			}
			int found = 0, total = 0;
			for (Implication im : basis(tr, s))
				if (im.getSupportSize() > 0) {
					total++;
					if (refs.containsKey(key(im.getPremise())))
						found++;
				}
			System.out.println("  rules " + ruleFiles.get(s).getName() + ": " + n + " rules, " + found + "/" + total
					+ " implications of support > 0 referenced"
					+ (unknown > 0 ? ", " + unknown + " rules with unknown attributes" : ""));
			ruleRefs.add(refs);
		}
	}

	private static String xml(String s) {
		return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
	}

	/** Sous-cas du devenir : règle inchangée ou enrichie (Pid), profil absorbé en tout ou en partie (Pex). */
	private static String detail(Before b) {
		switch (b.fate) {
		case PID:
			return b.forced == null || b.forced.isEmpty() ? "PID_UNCHANGED" : "PID_ENRICHED";
		case PEX:
			return b.absorbed != null && b.absorbed.equals(b.forced) ? "PEX_FULL" : "PEX_PARTIAL";
		default:
			return b.fate.toString();
		}
	}

	private static final String[] DETAILS = { "PID_UNCHANGED", "PID_ENRICHED", "PEX_FULL", "PEX_PARTIAL" };

	/** Arcs principaux d'une implication « avant ». */
	private static List<After> principal(Before b) {
		List<After> l = new ArrayList<>();
		if (b.fate == Fate.PID || b.fate == Fate.PEX) {
			if (b.target != null)
				l.add(b.target);
		} else if (b.fate == Fate.COV) {
			int min = Integer.MAX_VALUE;
			for (After a : b.cov)
				min = Math.min(min, a.content.cardinality());
			for (After a : b.cov)
				if (a.content.cardinality() == min)
					l.add(a);
		} else if (b.spl != null)
			l.addAll(b.spl);
		return l;
	}

	@Override
	public Object exec() throws Exception {
		ctx = read(inputFile, inputFormat);
		List<String> report = new ArrayList<>();
		LinkedHashMap<String, List<Integer>> lots = readLots(report);
		List<String> lotNames = new ArrayList<>(lots.keySet());
		List<int[]> lotList = new ArrayList<>();
		int[] lotIndex = new int[ctx.getAttributeCount()];
		for (int k = 0; k < lotNames.size(); k++) {
			List<Integer> l = lots.get(lotNames.get(k));
			lotList.add(l.stream().mapToInt(Integer::intValue).toArray());
			for (int a : l)
				lotIndex[a] = k;
		}
		System.out.println("running dg_chains (" + (fast ? "fast" : "reference") + ", minCover=" + minCover
				+ ") data: " + inputFile.getName() + " ( " + ctx.getObjectCount() + " x " + ctx.getAttributeCount()
				+ " )");
		for (String s : report)
			System.out.println("  " + s);
		Chrono chrono = new Chrono("dg_chains");
		chrono.start("analysis");
		List<Transition> tr = ImplicationFates.analyze(ctx, lotList, fast, minCover);
		chrono.stop("analysis");

		if (ruleFiles != null)
			loadRuleRefs(tr, lotNames, lots);
		List<Map<String, String>> ids = nodeIds(tr);
		writeCounts(tr, lotNames, ids);
		writeSignatures(tr, lotNames, ids);
		writeGraph(tr, lotNames, ids);
		try (PrintWriter w = new PrintWriter(new File(resultFolder, "fates.txt"), "UTF-8")) {
			if (indices) {
				for (int a = 0; a < ctx.getAttributeCount(); a++)
					w.printf("#%d %s%n", a, clean(ctx.getAttributeName(a)));
				w.println();
			}
			for (Transition t : tr) {
				w.print(ImplicationFates.format(t, indices ? null : ctx, lotIndex));
				w.println();
			}
		}
		if (writeBases)
			writeBases(tr, lotNames);
		if (contextFiles != null)
			writeContextsCheck(tr, lotNames, lots);

		if (verbose) {
			System.out.println("counts are  support 0 / support > 0");
			System.out.printf("%-14s %11s %9s %9s %9s %9s | %7s %9s %9s %9s%n", "+lot", "|B0|->|B1|", "Pid", "Pex",
					"Cov", "Dis", "New0", "New_o", "New_Y", "New_m");
			for (int k = 0; k < tr.size(); k++) {
				int[][] f = fateCounts(tr.get(k));
				int[][] n = kindCounts(tr.get(k));
				System.out.printf("%-14s %5d->%-5d %9s %9s %9s %9s | %7s %9s %9s %9s%n", "+" + lotNames.get(k + 1),
						tr.get(k).before.size(), tr.get(k).after.size(), p(f[0]), p(f[1]), p(f[2]), p(f[3]),
						p(n[Kind.NEW_EMPTY.ordinal()]), p(n[Kind.NEW_OLD.ordinal()]), p(n[Kind.NEW_LOT.ordinal()]),
						p(n[Kind.NEW_MIXED.ordinal()]));
			}
			System.out.println("sub-cases (support > 0)");
			System.out.printf("%-14s %14s %14s %14s %14s%n", "+lot", "Pid unchanged", "Pid enriched", "Pex full",
					"Pex partial");
			for (int k = 0; k < tr.size(); k++) {
				int[][] d = detailCounts(tr.get(k));
				System.out.printf("%-14s %14d %14d %14d %14d%n", "+" + lotNames.get(k + 1), d[0][1], d[1][1], d[2][1],
						d[3][1]);
			}
		}
		System.out.println("duration: " + chrono.getResult("analysis") + " ms, results in " + resultFolder);
		return tr;
	}

	private static String p(int[] c) {
		return c[0] + "/" + c[1];
	}

	private static int[][] fateCounts(Transition t) {
		int[][] f = new int[Fate.values().length][2];
		for (Before b : t.before)
			f[b.fate.ordinal()][b.rule.getSupportSize() > 0 ? 1 : 0]++;
		return f;
	}

	private static int[][] detailCounts(Transition t) {
		int[][] d = new int[DETAILS.length][2];
		for (Before b : t.before) {
			int i = Arrays.asList(DETAILS).indexOf(detail(b));
			if (i >= 0)
				d[i][b.rule.getSupportSize() > 0 ? 1 : 0]++;
		}
		return d;
	}

	private static int[][] kindCounts(Transition t) {
		int[][] n = new int[Kind.values().length][2];
		for (After a : t.after)
			n[a.kind.ordinal()][a.rule.getSupportSize() > 0 ? 1 : 0]++;
		return n;
	}

	/** Identifiants des implications de support ≥ graphSupport, par étape : prémisse → id. */
	private List<Map<String, String>> nodeIds(List<Transition> tr) {
		List<Map<String, String>> ids = new ArrayList<>();
		for (int s = 0; s <= tr.size(); s++) {
			Map<String, String> m = new HashMap<>();
			int c = 0;
			for (Implication im : basis(tr, s))
				if (im.getSupportSize() >= graphSupport)
					m.put(key(im.getPremise()), "S" + s + "_" + (c++));
			ids.add(m);
		}
		return ids;
	}

	private static List<Implication> basis(List<Transition> tr, int s) {
		List<Implication> basis = new ArrayList<>();
		if (s == 0)
			for (Before b : tr.get(0).before)
				basis.add(b.rule);
		else
			for (After a : tr.get(s - 1).after)
				basis.add(a.rule);
		return basis;
	}

	/** Ce que devient une implication « avant », pour un exemple. */
	private String becomes(Before b, int nextStep) {
		List<After> l = principal(b);
		if (l.isEmpty())
			return "";
		StringBuilder sb = new StringBuilder();
		for (After a : l) {
			if (sb.length() > 0)
				sb.append(" + ");
			String r = ref(nextStep, a.rule);
			sb.append(r.isEmpty() ? "" : "[" + r + "] ").append(text(a.rule));
		}
		return sb.toString();
	}

	private void writeCounts(List<Transition> tr, List<String> lotNames, List<Map<String, String>> ids)
			throws Exception {
		try (PrintWriter w = new PrintWriter(new File(resultFolder, "counts.csv"), "UTF-8")) {
			w.println("lot_added,B0,B1,category,support0,support_positive,example_id,example_ref,example_cross_relation,"
					+ "example,example_becomes");
			for (int k = 0; k < tr.size(); k++) {
				Transition t = tr.get(k);
				String head = csv(lotNames.get(k + 1)) + "," + t.before.size() + "," + t.after.size() + ",";
				Map<String, String> i0 = ids.get(k), i1 = ids.get(k + 1);
				// exemples « avant », par devenir et par sous-cas (ordre de préférence : preferred)
				Map<String, Before> exBefore = new HashMap<>();
				for (Before b : t.before) {
					if (!i0.containsKey(key(b.rule.getPremise())))
						continue;
					for (String c : new String[] { b.fate.toString(), detail(b) }) {
						Before e = exBefore.get(c);
						if (e == null || preferred(b.rule, e.rule))
							exBefore.put(c, b);
					}
				}
				Map<String, After> exAfter = new HashMap<>();
				for (After a : t.after) {
					if (!i1.containsKey(key(a.rule.getPremise())))
						continue;
					After e = exAfter.get(a.kind.toString());
					if (e == null || preferred(a.rule, e.rule))
						exAfter.put(a.kind.toString(), a);
				}
				int[][] f = fateCounts(t);
				for (Fate x : Fate.values())
					w.println(head + x + "," + f[x.ordinal()][0] + "," + f[x.ordinal()][1] + ","
							+ exampleBefore(exBefore.get(x.toString()), i0, k));
				int[][] d = detailCounts(t);
				for (int i = 0; i < DETAILS.length; i++)
					w.println(head + DETAILS[i] + "," + d[i][0] + "," + d[i][1] + ","
							+ exampleBefore(exBefore.get(DETAILS[i]), i0, k));
				int[][] n = kindCounts(t);
				for (Kind x : Kind.values())
					if (x != Kind.PID && x != Kind.PEX) {
						After e = exAfter.get(x.toString());
						w.println(head + x + "," + n[x.ordinal()][0] + "," + n[x.ordinal()][1] + ","
								+ (e == null ? ",,,,"
										: i1.get(key(e.rule.getPremise())) + "," + csv(ref(k + 1, e.rule)) + ","
												+ (cross(e.rule) ? "yes" : "no") + "," + csv(text(e.rule)) + ","));
					}
			}
		}
	}

	private String exampleBefore(Before b, Map<String, String> i0, int step) {
		if (b == null)
			return ",,,,";
		return i0.get(key(b.rule.getPremise())) + "," + csv(ref(step, b.rule)) + "," + (cross(b.rule) ? "yes" : "no")
				+ "," + csv(text(b.rule)) + "," + csv(becomes(b, step + 1));
	}

	/** Comptage des arcs par signature (devenir de la source, arc, sorte de la cible). */
	private void writeSignatures(List<Transition> tr, List<String> lotNames, List<Map<String, String>> ids)
			throws Exception {
		Kind[] kinds = Kind.values();
		try (PrintWriter w = new PrintWriter(new File(resultFolder, "signatures.csv"), "UTF-8")) {
			w.println("lot_added,source_fate,arc,target_kind,count_all,count_principal,example_source_id,"
					+ "example_target_id,example_source_ref,example_target_ref,example_cross_relation,example_source,"
					+ "example_target");
			for (int k = 0; k < tr.size(); k++) {
				Transition t = tr.get(k);
				Map<String, String> i0 = ids.get(k), i1 = ids.get(k + 1);
				Map<String, int[]> count = new LinkedHashMap<>();
				Map<String, Object[]> example = new HashMap<>();
				for (Fate f : Fate.values()) {
					String[] arcs = f == Fate.DIS ? new String[] { "spl" } : new String[] { "inh", "cov" };
					for (String arc : arcs)
						for (Kind x : kinds)
							count.put(f + "," + arc + "," + x, new int[2]);
				}
				for (Before b : t.before) {
					if (!i0.containsKey(key(b.rule.getPremise())))
						continue;
					List<After> princ = principal(b);
					List<List<After>> sets = new ArrayList<>();
					List<String> arcs = new ArrayList<>();
					if (b.fate == Fate.DIS) {
						if (b.spl != null) {
							sets.add(b.spl);
							arcs.add("spl");
						}
					} else {
						sets.add(b.inh);
						arcs.add("inh");
						sets.add(b.cov);
						arcs.add("cov");
					}
					for (int i = 0; i < sets.size(); i++) {
						String arc = arcs.get(i);
						for (After a : sets.get(i)) {
							if (!i1.containsKey(key(a.rule.getPremise())))
								continue;
							String sig = b.fate + "," + arc + "," + a.kind;
							int[] c = count.computeIfAbsent(sig, x -> new int[2]);
							c[0]++;
							boolean isPrincipal = princ.contains(a)
									&& (arc.equals("spl") || (arc.equals("inh") && b.fate != Fate.COV)
											|| (arc.equals("cov") && b.fate == Fate.COV));
							if (isPrincipal)
								c[1]++;
							Object[] e = example.get(sig);
							if (e == null || better(b, a, (Before) e[0], (After) e[1]))
								example.put(sig, new Object[] { b, a });
						}
					}
				}
				for (Map.Entry<String, int[]> e : count.entrySet()) {
					Object[] ex = example.get(e.getKey());
					String exs = ",,,,,,";
					if (ex != null) {
						Before b = (Before) ex[0];
						After a = (After) ex[1];
						exs = i0.get(key(b.rule.getPremise())) + "," + i1.get(key(a.rule.getPremise())) + ","
								+ csv(ref(k, b.rule)) + "," + csv(ref(k + 1, a.rule)) + ","
								+ (cross(b.rule) && cross(a.rule) ? "yes" : "no") + "," + csv(text(b.rule)) + ","
								+ csv(text(a.rule));
					}
					w.println(csv(lotNames.get(k + 1)) + "," + e.getKey() + "," + e.getValue()[0] + ","
							+ e.getValue()[1] + "," + exs);
				}
			}
		}
	}

	/**
	 * Exemple d'arc préféré : source et cible reliant chacune au moins deux
	 * relations, puis l'ordre de {@link #preferred} sur la source, puis sur la
	 * cible.
	 */
	private boolean better(Before b, After a, Before b0, After a0) {
		boolean c = cross(b.rule) && cross(a.rule), c0 = cross(b0.rule) && cross(a0.rule);
		if (c != c0)
			return c;
		if (b.rule != b0.rule)
			return preferred(b.rule, b0.rule);
		return preferred(a.rule, a0.rule);
	}

	private void writeBases(List<Transition> tr, List<String> lotNames) throws Exception {
		File dir = new File(resultFolder, "bases");
		if (!dir.exists() && !dir.mkdirs())
			throw new Exception("folder " + dir + " cannot be created");
		RuleExporter exporter = RuleExporters.fromFormat("TXT");
		for (int s = 0; s <= tr.size(); s++) {
			try (PrintWriter w = new PrintWriter(new File(dir, "S" + s + "_" + lotNames.get(s) + ".txt"), "UTF-8")) {
				exporter.export(w, basis(tr, s), ctx);
			}
		}
	}

	/**
	 * Mode -contexts : tableau de contrôle de la série ; avec -checkBases, base de
	 * chaque contexte par LinCbO (telle quelle, puis restreinte aux attributs
	 * suivis) comparée à la base du suivi incrémental.
	 */
	private void writeContextsCheck(List<Transition> tr, List<String> lotNames, Map<String, List<Integer>> lots)
			throws Exception {
		int nAttr = ctx.getAttributeCount();
		boolean[] followed = new boolean[nAttr];
		for (List<Integer> l : lots.values())
			for (int a : l)
				followed[a] = true;
		try (PrintWriter w = new PrintWriter(new File(resultFolder, "contexts_check.csv"), "UTF-8")) {
			w.println("context,file,objects,attributes,attributes_followed,dg_total,dg_support_positive,"
					+ "dg_max_support,dg_max_premise,dg_max_premise_plus_conclusion,dg_ms,followed_basis_equal");
			List<File> files = new ArrayList<>(contextFiles);
			files.add(inputFile);
			for (int k = 0; k < series.size(); k++) {
				IBinaryContext c = series.get(k);
				int[] t = toFinal.get(k);
				List<Integer> kept = new ArrayList<>();
				for (int b = 0; b < t.length; b++)
					if (t[b] >= 0 && followed[t[b]])
						kept.add(b);
				StringBuilder sb = new StringBuilder();
				sb.append(csv(lotNames.get(k))).append(',').append(csv(files.get(k).getName())).append(',')
						.append(c.getObjectCount()).append(',').append(c.getAttributeCount()).append(',')
						.append(kept.size());
				if (checkBases) {
					// base du contexte tel quel (comparable aux tableaux DGB)
					long t0 = System.currentTimeMillis();
					LinCbO full = new LinCbO(c);
					full.run();
					List<Implication> bf = full.getResult();
					long ms = System.currentTimeMillis() - t0;
					int pos = 0, maxSup = 0, maxP = 0, maxPC = 0;
					for (Implication im : bf) {
						if (im.getSupportSize() == 0)
							continue;
						pos++;
						maxSup = Math.max(maxSup, im.getSupportSize());
						maxP = Math.max(maxP, im.getPremise().cardinality());
						ISet pc = im.getPremise().clone();
						pc.addAll(im.getConclusion());
						maxPC = Math.max(maxPC, pc.cardinality());
					}
					sb.append(',').append(bf.size()).append(',').append(pos).append(',').append(maxSup).append(',')
							.append(maxP).append(',').append(maxPC).append(',').append(ms);
					// base de la restriction aux attributs suivis, traduite dans le dernier contexte
					BinaryContext sub = new BinaryContext(c.getObjectCount(), kept.size(), lotNames.get(k),
							ctx.getFactory());
					for (int o = 0; o < c.getObjectCount(); o++)
						sub.addObjectName(c.getObjectName(o));
					for (int j = 0; j < kept.size(); j++) {
						sub.addAttributeName(c.getAttributeName(kept.get(j)));
						for (Iterator<Integer> it = c.getExtent(kept.get(j)).iterator(); it.hasNext();)
							sub.set(it.next(), j, true);
					}
					LinCbO lin = new LinCbO(sub);
					lin.run();
					Map<String, Integer> ref = new HashMap<>();
					for (Implication im : lin.getResult()) {
						ISet p = ctx.getFactory().createSet(nAttr);
						for (Iterator<Integer> it = im.getPremise().iterator(); it.hasNext();)
							p.add(t[kept.get(it.next())]);
						ref.put(key(p), im.getSupportSize());
					}
					Map<String, Integer> inc = new HashMap<>();
					for (Implication im : basis(tr, k))
						inc.put(key(im.getPremise()), im.getSupportSize());
					sb.append(',').append(ref.equals(inc) ? "yes" : "NO (" + ref.size() + " vs " + inc.size() + ")");
				} else
					sb.append(",,,,,,,");
				w.println(sb);
			}
		}
	}

	/** Nœuds = implications de support ≥ graphSupport de chaque étape ; arcs d'une étape à la suivante. */
	private void writeGraph(List<Transition> tr, List<String> lotNames, List<Map<String, String>> ids)
			throws Exception {
		int steps = tr.size() + 1;
		List<String[]> nodes = new ArrayList<>();
		Map<String, String[]> byId = new HashMap<>();
		for (int s = 0; s < steps; s++) {
			Map<String, String> m = ids.get(s);
			for (Implication im : basis(tr, s)) {
				String id = m.get(key(im.getPremise()));
				if (id == null)
					continue;
				String[] nd = { id, String.valueOf(s), lotNames.get(s), names(im.getPremise()),
						names(im.getConclusion()), String.valueOf(im.getSupportSize()), s < steps - 1 ? "" : "-",
						s > 0 ? "" : "-", s < steps - 1 ? "" : "-", ref(s, im) };
				nodes.add(nd);
				byId.put(id, nd);
			}
		}
		List<String[]> edges = new ArrayList<>();
		int group = 0;
		for (int k = 0; k < tr.size(); k++) {
			Transition t = tr.get(k);
			Map<String, String> i0 = ids.get(k), i1 = ids.get(k + 1);
			for (After a : t.after) {
				String id = i1.get(key(a.rule.getPremise()));
				if (id != null)
					byId.get(id)[7] = a.kind.toString();
			}
			for (Before b : t.before) {
				String src = i0.get(key(b.rule.getPremise()));
				if (src == null)
					continue;
				byId.get(src)[6] = b.fate + (b.absorbed != null ? " +" + names(b.absorbed) : "");
				byId.get(src)[8] = detail(b);
				if (arcSet == ArcSet.ALL) {
					for (After a : b.inh)
						addEdge(edges, src, i1, a, "inh", "");
					for (After a : b.cov)
						addEdge(edges, src, i1, a, "cov", "");
				} else if (b.fate == Fate.PID || b.fate == Fate.PEX) {
					addEdge(edges, src, i1, b.target, "inh", "");
				} else if (b.fate == Fate.COV) {
					for (After a : principal(b))
						addEdge(edges, src, i1, a, "cov", "");
				}
				if (b.spl != null) {
					group++;
					for (After a : b.spl)
						addEdge(edges, src, i1, a, "spl", "g" + group);
				}
			}
		}
		try (PrintWriter w = new PrintWriter(new File(resultFolder, "nodes.csv"), "UTF-8")) {
			w.println("id,step,lot_added,premise,conclusion,support,fate_next,kind,fate_detail,rule_ref");
			for (String[] nd : nodes)
				w.println(nd[0] + "," + nd[1] + "," + csv(nd[2]) + "," + csv(nd[3]) + "," + csv(nd[4]) + "," + nd[5]
						+ "," + csv(nd[6]) + "," + nd[7] + "," + nd[8] + "," + csv(nd[9]));
		}
		try (PrintWriter w = new PrintWriter(new File(resultFolder, "edges.csv"), "UTF-8")) {
			w.println("source,target,type,spl_group");
			for (String[] e : edges)
				w.println(String.join(",", e));
		}
		try (PrintWriter w = new PrintWriter(new File(resultFolder, "chains.graphml"), "UTF-8")) {
			w.println("<?xml version=\"1.0\" encoding=\"UTF-8\"?>");
			w.println("<graphml xmlns=\"http://graphml.graphdrawing.org/xmlns\">");
			String[] keys = { "step", "lot_added", "premise", "conclusion", "support", "fate_next", "kind",
					"fate_detail", "rule_ref" };
			String[] types = { "int", "string", "string", "string", "int", "string", "string", "string", "string" };
			for (int i = 0; i < keys.length; i++)
				w.println("<key id=\"" + keys[i] + "\" for=\"node\" attr.name=\"" + keys[i] + "\" attr.type=\""
						+ types[i] + "\"/>");
			w.println("<key id=\"type\" for=\"edge\" attr.name=\"type\" attr.type=\"string\"/>");
			w.println("<key id=\"spl_group\" for=\"edge\" attr.name=\"spl_group\" attr.type=\"string\"/>");
			w.println("<graph id=\"chains\" edgedefault=\"directed\">");
			for (String[] nd : nodes) {
				w.print("<node id=\"" + nd[0] + "\">");
				for (int i = 0; i < keys.length; i++)
					w.print("<data key=\"" + keys[i] + "\">" + xml(nd[i + 1]) + "</data>");
				w.println("</node>");
			}
			int i = 0;
			for (String[] e : edges)
				w.println("<edge id=\"e" + (i++) + "\" source=\"" + e[0] + "\" target=\"" + e[1]
						+ "\"><data key=\"type\">" + e[2] + "</data><data key=\"spl_group\">" + e[3]
						+ "</data></edge>");
			w.println("</graph>");
			w.println("</graphml>");
		}
		if (verbose)
			System.out.println("graph: " + nodes.size() + " implications, " + edges.size() + " arcs (" + arcSet
					+ ", support >= " + graphSupport + ")");
	}

	private static void addEdge(List<String[]> edges, String src, Map<String, String> next, After a, String type,
			String group) {
		if (a == null)
			return;
		String dst = next.get(key(a.rule.getPremise()));
		if (dst != null)
			edges.add(new String[] { src, dst, type, group });
	}
}
