/*
 * Copyright (c) 2026 LIRMM — BSD 3-Clause License
 * See LICENSE file in the project root for full license text.
 */
package fr.lirmm.fca4j.command;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.util.List;
import java.util.Locale;

import org.apache.commons.cli.CommandLine;
import org.apache.commons.cli.Option;

import fr.lirmm.fca4j.cli.io.RCFALReader;
import fr.lirmm.fca4j.cli.io.RCFTReader;
import fr.lirmm.fca4j.core.IBinaryContext;
import fr.lirmm.fca4j.core.RCAFamily;
import fr.lirmm.fca4j.core.RCAFamily.RelationalContext;
import fr.lirmm.fca4j.iset.ISetContext;
import fr.lirmm.fca4j.util.RCAFamilyComparator;
import fr.lirmm.fca4j.util.RCAFamilyComparator.ContextMatch;
import fr.lirmm.fca4j.util.RCAFamilyComparator.Kind;
import fr.lirmm.fca4j.util.RCAFamilyComparator.Options;
import fr.lirmm.fca4j.util.RCAFamilyComparator.Report;

/**
 * Commande COMPARE : compare deux fichiers, contextes formels ou familles RCA,
 * dans n'importe quelle combinaison.
 * <ul>
 * <li>contexte / contexte : objets, attributs et incidence (par noms) ;</li>
 * <li>famille / famille : structure, opérateurs et contenu des contextes ;</li>
 * <li>famille / contexte (dans un sens ou dans l'autre) : recherche du
 * contexte, ou du contexte le plus proche, parmi les contextes formels et
 * relationnels de la famille, puis comparaison détaillée avec celui-ci.</li>
 * </ul>
 * La comparaison elle-même est faite par {@link RCAFamilyComparator}.
 */
public class Compare extends Command {

	/** Nature d'un fichier d'entrée. */
	enum InputKind {
		CONTEXT, FAMILY
	}

	/** Un fichier d'entrée et son format. */
	static class Input {
		File file;
		InputKind kind;
		ContextFormat contextFormat;
		FamilyFormat familyFormat;
	}

	/** The inputs. */
	protected Input input1, input2;

	/** The comparison options. */
	protected Options compareOptions;

	/** Name of the context looked for in a family (family/context comparison). */
	protected String ctxName;

	/** Number of candidate contexts listed (family/context comparison). */
	protected int top;

	/** One-line output. */
	protected boolean quiet;

	/** The report file, null for standard output. */
	protected File reportFile;

	/**
	 * Instantiates a new compare command.
	 *
	 * @param setContext the set context
	 */
	public Compare(ISetContext setContext) {
		super("compare",
				"compare two formal contexts, two relational context families, or look for a formal context (or the closest one) inside a family",
				"input1", "input2", setContext);
	}

	/**
	 * Creates the options.
	 */
	@Override
	void createOptions() {
		String formats = "supported formats are:\n* contexts: CXT, SLF, XML, CEX, CSV\n* families: RCFT, RCFGZ, RCFAL\ndefault: guessed from the file extension";
		options.addOption(Option.builder("f1").desc("format of the first input, " + formats).hasArg()
				.argName("FORMAT").build());
		options.addOption(Option.builder("f2").desc("format of the second input (same formats)").hasArg()
				.argName("FORMAT").build());
		options.addOption(Option.builder("n")
				.desc("family/context comparison: name of the context looked for in the family (default: context file name without extension)")
				.hasArg().argName("CONTEXT").build());
		options.addOption(Option.builder("top")
				.desc("family/context comparison: number of closest contexts listed (default 5)").hasArg()
				.argName("N").build());
		options.addOption(Option.builder("name").desc("also compare family names").build());
		options.addOption(Option.builder("order")
				.desc("also require the same order of contexts, objects and attributes").build());
		options.addOption(Option.builder("max")
				.desc("max detailed differences per location and kind (default 20, 0 = no limit)").hasArg()
				.argName("N").build());
		options.addOption(Option.builder("q").desc("quiet: print a single result line").build());
		options.addOption(Option.builder("r").desc("write the report to FILE (UTF-8) instead of standard output")
				.hasArg().argName("FILE").build());
		declareCommon();
	}

	/**
	 * Check options.
	 *
	 * @param line the command line
	 * @throws Exception the exception
	 */
	@Override
	public void checkOptions(CommandLine line) throws Exception {
		List<String> args = line.getArgList();
		for (String arg : args) {
			if (name().equalsIgnoreCase(arg)) {
				args.remove(arg);
				break;
			}
		}
		if (args.size() < 2)
			throw new Exception("two input files are expected");
		input1 = checkInput(line, args.get(0), "f1");
		input2 = checkInput(line, args.get(1), "f2");

		compareOptions = new Options().checkFamilyName(line.hasOption("name")).checkOrder(line.hasOption("order"));
		if (line.hasOption("max"))
			compareOptions.maxDetails(parseInt(line, "max"));
		top = line.hasOption("top") ? Math.max(1, parseInt(line, "top")) : 5;
		ctxName = line.getOptionValue("n");
		quiet = line.hasOption("q");
		reportFile = line.hasOption("r") ? new File(line.getOptionValue("r")) : null;

		checkImplementation(line);
		checkSeparator(line);
		checkVerbose(line);
	}

	/**
	 * Exec.
	 *
	 * @return the comparison report, or the list of context matches for a
	 *         family/context comparison
	 * @throws Exception the exception
	 */
	@Override
	public Object exec() throws Exception {
		long start = System.currentTimeMillis();
		Object result;
		StringBuilder out = new StringBuilder();
		if (!quiet)
			out.append("compare ").append(input1.file.getPath()).append(" (").append(formatOf(input1))
					.append(")\n   with ").append(input2.file.getPath()).append(" (").append(formatOf(input2))
					.append(")\n\n");

		if (input1.kind == InputKind.CONTEXT && input2.kind == InputKind.CONTEXT) {
			Report report = RCAFamilyComparator.compare(readCtx(input1), readCtx(input2), compareOptions);
			out.append(quiet ? oneLine(report) : report.toString());
			result = report;
		} else if (input1.kind == InputKind.FAMILY && input2.kind == InputKind.FAMILY) {
			Report report = RCAFamilyComparator.compare(readFamily(input1), readFamily(input2), compareOptions);
			out.append(quiet ? oneLine(report) : report.toString());
			result = report;
		} else {
			boolean familyFirst = input1.kind == InputKind.FAMILY;
			RCAFamily family = readFamily(familyFirst ? input1 : input2);
			IBinaryContext ctx = readCtx(familyFirst ? input2 : input1);
			result = searchContext(family, ctx, familyFirst, out);
		}

		if (verbose && !quiet)
			out.append("\ncomparison done in ").append(System.currentTimeMillis() - start).append(" ms\n");
		if (reportFile == null) {
			System.out.print(out);
			System.out.flush();
		} else {
			try (PrintWriter w = new PrintWriter(
					new OutputStreamWriter(new FileOutputStream(reportFile), "UTF-8"))) {
				w.print(out);
			}
			if (verbose)
				System.out.println("report written to " + reportFile.getPath());
		}
		return result;
	}

	/**
	 * Family / context comparison: ranks the contexts of the family, then
	 * compares the context with the selected one.
	 */
	private List<ContextMatch> searchContext(RCAFamily family, IBinaryContext ctx, boolean familyFirst,
			StringBuilder out) {
		List<ContextMatch> matches = RCAFamilyComparator.findContext(family, ctx, compareOptions);

		// selected context: the one named by -n if any, otherwise the closest one
		ContextMatch selected = null;
		boolean namedNotFound = false;
		if (ctxName != null) {
			for (ContextMatch m : matches)
				if (hasName(m, ctxName)) {
					selected = m;
					break;
				}
			namedNotFound = selected == null;
		}
		if (selected == null && !matches.isEmpty() && matches.get(0).getScore() > 0)
			selected = matches.get(0);

		Report report = null;
		if (selected != null)
			report = familyFirst ? RCAFamilyComparator.compare(selected.getContext().getContext(), ctx, compareOptions)
					: RCAFamilyComparator.compare(ctx, selected.getContext().getContext(), compareOptions);

		String verdict;
		if (selected == null)
			verdict = "NOT FOUND";
		else if (selected.isIdentical())
			verdict = "FOUND " + selected.getLocation();
		else
			// a context chosen by name (-n) is not necessarily the closest one
			verdict = String.format(Locale.ROOT, "%s %s score=%.3f, %d difference(s)",
					ctxName != null && !namedNotFound ? "DIFFERENT" : "CLOSEST", selected.getLocation(),
					selected.getScore(), report.getDifferenceCount());

		if (quiet) {
			out.append(verdict).append('\n');
			return matches;
		}
		out.append("family \"").append(family.getName()).append("\" (").append(family.getFormalContexts().size())
				.append(" formal / ").append(family.getRelationalContexts().size())
				.append(" relational contexts), context \"").append(ctx.getName()).append("\" (")
				.append(ctx.getObjectCount()).append('x').append(ctx.getAttributeCount()).append(")\n");
		if (namedNotFound)
			out.append("no context named \"").append(ctxName).append("\" in the family\n");
		out.append("Result: ").append(verdict).append("\n\n");
		// contexts sharing nothing with the searched one are not listed
		int related = 0;
		for (ContextMatch m : matches)
			if (m.getScore() > 0)
				related++;
		if (related == 0)
			out.append("no context of the family shares objects or attributes with this context\n");
		else {
			out.append("closest contexts (Jaccard similarity on objects, attributes, incidence):\n");
			for (int i = 0; i < Math.min(top, related); i++)
				out.append(String.format(Locale.ROOT, "  %2d. ", i + 1)).append(matches.get(i)).append('\n');
			if (related > top)
				out.append("  ... ").append(related - top).append(" more related context(s)\n");
		}
		if (report != null)
			out.append('\n').append(report);
		return matches;
	}

	/** True if the context (or, for a relational context, its relation) has this name. */
	private static boolean hasName(ContextMatch m, String name) {
		if (name.equals(m.getContext().getName()))
			return true;
		return m.isRelational() && name.equals(((RelationalContext) m.getContext()).getRelationName());
	}

	/**
	 * Determines the kind and format of an input file.
	 */
	private Input checkInput(CommandLine line, String fileName, String opt) throws Exception {
		Input in = new Input();
		in.file = new File(fileName);
		if (!in.file.isFile())
			throw new Exception("the specified input file path is not found: " + fileName);
		if (line.hasOption(opt)) {
			String f = line.getOptionValue(opt).toUpperCase();
			try {
				in.contextFormat = ContextFormat.valueOf(f);
			} catch (IllegalArgumentException e) {
				try {
					in.familyFormat = FamilyFormat.valueOf(f);
				} catch (IllegalArgumentException e2) {
					throw new Exception("unknown format for -" + opt + ": " + line.getOptionValue(opt));
				}
			}
		} else {
			in.contextFormat = suggestContextFormat(fileName);
			if (in.contextFormat == null)
				in.familyFormat = suggestFamilyFormat(fileName);
			if (in.contextFormat == null && in.familyFormat == null)
				throw new Exception("cannot guess the format of " + fileName + ", use -" + opt);
		}
		in.kind = in.contextFormat != null ? InputKind.CONTEXT : InputKind.FAMILY;
		return in;
	}

	private IBinaryContext readCtx(Input in) throws Exception {
		IBinaryContext ctx = readContext(in.contextFormat, in.file);
		// readers give generic names (e.g. CXT_Context): use the file name
		ctx.setName(baseName(in.file));
		return ctx;
	}

	private RCAFamily readFamily(Input in) throws Exception {
		switch (in.familyFormat) {
		case RCFAL:
			return RCFALReader.read(in.file.getPath());
		case RCFGZ:
			return RCFTReader.read(in.file.getPath(), true);
		case RCFT:
		default:
			return RCFTReader.read(in.file.getPath(), false);
		}
	}

	private static String formatOf(Input in) {
		return in.kind == InputKind.CONTEXT ? "context " + in.contextFormat : "family " + in.familyFormat;
	}

	private static String baseName(File f) {
		String n = f.getName();
		int dot = n.lastIndexOf('.');
		return dot > 0 ? n.substring(0, dot) : n;
	}

	private static String oneLine(Report report) {
		StringBuilder sb = new StringBuilder(
				report.isIdentical() ? "IDENTICAL" : report.getDifferenceCount() + " difference(s)");
		for (Kind k : Kind.values()) {
			int n = report.getCount(k);
			if (n > 0)
				sb.append(' ').append(k).append('=').append(n);
		}
		return sb.append('\n').toString();
	}

	private static int parseInt(CommandLine line, String opt) throws Exception {
		try {
			return Integer.parseInt(line.getOptionValue(opt));
		} catch (NumberFormatException e) {
			throw new Exception("integer expected for -" + opt + ": " + line.getOptionValue(opt));
		}
	}
}
