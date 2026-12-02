/*
 * Copyright (c) 2026 LIRMM — BSD 3-Clause License
 * See LICENSE file in the project root for full license text.
 */
package fr.lirmm.fca4j.cli.io;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import fr.lirmm.fca4j.algo.ImplicationFates;
import fr.lirmm.fca4j.algo.ImplicationFates.After;
import fr.lirmm.fca4j.algo.ImplicationFates.Before;
import fr.lirmm.fca4j.algo.ImplicationFates.Fate;
import fr.lirmm.fca4j.algo.ImplicationFates.Kind;
import fr.lirmm.fca4j.algo.ImplicationFates.Transition;
import fr.lirmm.fca4j.core.IBinaryContext;
import fr.lirmm.fca4j.iset.std.LongArraySetFactory;

/**
 * Analyse du devenir des implications de la base de Duquenne-Guigues quand on
 * ajoute les attributs d'un contexte par lots.
 *
 * <pre>
 * java fr.lirmm.fca4j.cli.io.ImplicationFatesRunner context.(cxt|slf) lots.txt
 *      [-fast] [-minCover n] [-keepTrivial] [-details report.txt [-indices]]
 * </pre>
 *
 * <p>Fichier de lots : une ligne {@code Nom = regex} par motif (expression
 * régulière Java cherchée dans le nom de l'attribut) ; {@code #} commente.
 * Plusieurs lignes de même nom forment un seul lot. Les lots sont pris dans
 * l'ordre de première apparition, le premier étant la base. Un attribut va au
 * lot de la première ligne qui le reconnaît ; un attribut qu'aucune ligne ne
 * reconnaît est ignoré (et signalé). Le nom {@code -} désigne les attributs à
 * écarter (par exemple {@code - = ^exist_\w+\(_ALL_OBJECTS_\)$} pour les
 * attributs relationnels vers le concept sommet).
 *
 * <p>Options :
 * <ul>
 * <li>{@code -fast} : options shortcuts et lazySaturation de
 * {@code DGBasis_AttributeIncremental} ;</li>
 * <li>{@code -minCover n} : support minimal d'une implication couvrante (1 =
 * les implications de support nul ne couvrent plus rien) ;</li>
 * <li>{@code -keepTrivial} : garde les attributs d'extension vide ou pleine
 * (écartés par défaut : ils n'ajoutent que {m} ⇒ M ou ∅ ⇒ {m}) ;</li>
 * <li>{@code -details f} : écrit le détail de chaque transition dans f ;</li>
 * <li>{@code -indices} : dans le détail, attributs écrits par leur numéro
 * {@code #i}, avec une légende en tête (utile quand les noms d'attributs sont
 * longs, comme les attributs relationnels d'ACR).</li>
 * </ul>
 */
public class ImplicationFatesRunner {

	/** Nom de lot réservé aux attributs à écarter. */
	private static final String IGNORE = "-";

	public static void main(String[] args) throws Exception {
		if (args.length < 2) {
			System.err.println("usage: ImplicationFatesRunner context.(cxt|slf) lots.txt "
					+ "[-fast] [-minCover n] [-keepTrivial] [-details report.txt [-indices]]");
			System.exit(1);
		}
		boolean fast = false, keepTrivial = false, indices = false;
		int minCover = 0;
		String details = null;
		for (int i = 2; i < args.length; i++) {
			switch (args[i]) {
			case "-fast":
				fast = true;
				break;
			case "-keepTrivial":
				keepTrivial = true;
				break;
			case "-indices":
				indices = true;
				break;
			case "-minCover":
				minCover = Integer.parseInt(args[++i]);
				break;
			case "-details":
				details = args[++i];
				break;
			default:
				throw new IllegalArgumentException("unknown option " + args[i]);
			}
		}
		IBinaryContext ctx = read(new File(args[0]));
		int nAttr = ctx.getAttributeCount(), nObj = ctx.getObjectCount();
		System.out.printf("context %s : %d objects x %d attributes%n", args[0], nObj, nAttr);

		// lots
		List<String> lineNames = new ArrayList<>();
		List<Pattern> linePatterns = new ArrayList<>();
		for (String line : Files.readAllLines(new File(args[1]).toPath(), StandardCharsets.UTF_8)) {
			line = line.trim();
			if (line.isEmpty() || line.startsWith("#")) {
				continue;
			}
			int eq = line.indexOf('=');
			if (eq < 0) {
				throw new IllegalArgumentException("bad lot line: " + line);
			}
			lineNames.add(line.substring(0, eq).trim());
			linePatterns.add(Pattern.compile(line.substring(eq + 1).trim()));
		}
		Map<String, List<Integer>> lots = new LinkedHashMap<>();
		for (String n : lineNames) {
			if (!IGNORE.equals(n)) {
				lots.putIfAbsent(n, new ArrayList<>());
			}
		}
		int trivial = 0, ignored = 0;
		List<String> unmatched = new ArrayList<>();
		for (int a = 0; a < nAttr; a++) {
			int e = ctx.getExtent(a).cardinality();
			if (!keepTrivial && (e == 0 || e == nObj)) {
				trivial++;
				continue;
			}
			String name = clean(ctx.getAttributeName(a));
			boolean found = false;
			for (int l = 0; l < linePatterns.size() && !found; l++) {
				if (linePatterns.get(l).matcher(name).find()) {
					if (IGNORE.equals(lineNames.get(l))) {
						ignored++;
					} else {
						lots.get(lineNames.get(l)).add(a);
					}
					found = true;
				}
			}
			if (!found) {
				unmatched.add(name);
			}
		}
		System.out.printf("trivial attributes dropped (empty or full extent) : %d%n", trivial);
		System.out.printf("attributes excluded by '-' lines : %d%n", ignored);
		System.out.printf("unmatched attributes ignored : %d%n", unmatched.size());
		for (int i = 0; i < Math.min(10, unmatched.size()); i++) {
			System.out.println("   " + unmatched.get(i));
		}
		List<String> names = new ArrayList<>(lots.keySet());
		List<int[]> lotList = new ArrayList<>();
		int[] lotOf = new int[nAttr];
		for (int k = 0; k < names.size(); k++) {
			List<Integer> l = lots.get(names.get(k));
			System.out.printf("lot %d %-12s : %d attributes%n", k, names.get(k), l.size());
			lotList.add(l.stream().mapToInt(Integer::intValue).toArray());
			for (int a : l) {
				lotOf[a] = k;
			}
		}

		long t0 = System.nanoTime();
		List<Transition> tr = ImplicationFates.analyze(ctx, lotList, fast, minCover);
		System.out.printf("analysis : %.1f s (fast=%b, minCover=%d)%n%n", (System.nanoTime() - t0) / 1e9, fast,
				minCover);

		System.out.println("counts are  support 0 / support > 0");
		System.out.printf("%-12s %11s %9s %9s %9s %9s | %7s %9s %9s %9s%n", "+lot", "|B0|->|B1|", "Pid", "Pex", "Cov",
				"Dis", "New0", "New_o", "New_Y", "New_m");
		for (int k = 0; k < tr.size(); k++) {
			Transition t = tr.get(k);
			int[][] f = new int[Fate.values().length][2];
			for (Before b : t.before) {
				f[b.fate.ordinal()][b.rule.getSupportSize() > 0 ? 1 : 0]++;
			}
			int[][] n = new int[Kind.values().length][2];
			for (After a : t.after) {
				n[a.kind.ordinal()][a.rule.getSupportSize() > 0 ? 1 : 0]++;
			}
			System.out.printf("%-12s %5d->%-5d %9s %9s %9s %9s | %7s %9s %9s %9s%n", "+" + names.get(k + 1),
					t.before.size(), t.after.size(), p(f[0]), p(f[1]), p(f[2]), p(f[3]), p(n[Kind.NEW_EMPTY.ordinal()]),
					p(n[Kind.NEW_OLD.ordinal()]), p(n[Kind.NEW_LOT.ordinal()]), p(n[Kind.NEW_MIXED.ordinal()]));
		}
		if (details != null) {
			try (PrintWriter w = new PrintWriter(details, "UTF-8")) {
				if (indices) {
					for (int a = 0; a < nAttr; a++) {
						w.printf("#%d [%s] %s%n", a, names.get(lotOf[a]), clean(ctx.getAttributeName(a)));
					}
					w.println();
				}
				for (Transition t : tr) {
					w.print(ImplicationFates.format(t, indices ? null : ctx, lotOf));
					w.println();
				}
			}
			System.out.println("details written to " + details);
		}
	}

	private static String p(int[] c) {
		return c[0] + "/" + c[1];
	}

	private static String clean(String s) {
		return s.replace("﻿", "").trim();
	}

	/** Lit un contexte .cxt (UTF-8) ou .slf. */
	static IBinaryContext read(File f) throws IOException {
		String n = f.getName().toLowerCase();
		if (n.endsWith(".cxt")) {
			try (BufferedReader r = new BufferedReader(
					new InputStreamReader(new FileInputStream(f), StandardCharsets.UTF_8))) {
				return CXTReader.read(r, new LongArraySetFactory());
			}
		}
		if (n.endsWith(".slf")) {
			return SLFReader.read(f, new LongArraySetFactory());
		}
		throw new IOException("unsupported context format: " + f);
	}
}
