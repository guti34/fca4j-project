/*
 * Copyright (c) 2026 LIRMM — BSD 3-Clause License
 * See LICENSE file in the project root for full license text.
 */
package fr.lirmm.fca4j.algo;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;

import fr.lirmm.fca4j.core.BinaryContext;
import fr.lirmm.fca4j.core.IBinaryContext;
import fr.lirmm.fca4j.iset.ISet;
import fr.lirmm.fca4j.iset.ISetFactory;
import fr.lirmm.fca4j.iset.std.LongArraySetFactory;

/**
 * Validation de {@link ImplicationFates} :
 * <ol>
 * <li>exemple courant du working document (Tables 1-4) : reproduit les
 * figures 1 à 3 ;</li>
 * <li>contextes aléatoires découpés en lots : vérifie les propriétés
 * attendues (partition des devenirs, Prop. 3 inh ⇒ cov, S ⊆ force(P), spl
 * redonne le contenu et aucun contenu seul ne le couvre, unicité de la cible
 * Pex, toute implication « après » héritée ou New).</li>
 * </ol>
 *
 * <pre>
 * java fr.lirmm.fca4j.algo.ImplicationFatesAudit [nContexts] [seed]
 * </pre>
 */
public class ImplicationFatesAudit {

	/** Contexte des Tables 1 à 4 ; attributs 1..9 aux indices 0..8. */
	static IBinaryContext paperContext(ISetFactory f) {
		int[][] rows = { { 3, 5, 6, 9 }, { 1, 2, 3, 4, 5, 6, 8, 9 }, { 2, 4, 6, 7, 8, 9 }, { 4, 8, 9 },
				{ 1, 2, 5, 6, 8 }, { 2, 3, 4, 5, 6, 7, 8, 9 } };
		BinaryContext c = new BinaryContext(rows.length, 9, "paper", f);
		for (int a = 1; a <= 9; a++) {
			c.addAttributeName(String.valueOf(a));
		}
		for (int o = 0; o < rows.length; o++) {
			c.addObjectName(String.valueOf(o + 1));
			for (int a : rows[o]) {
				c.set(o, a - 1, true);
			}
		}
		return c;
	}

	static int[] lotIndex(List<int[]> lots, int nAttr) {
		int[] r = new int[nAttr];
		for (int k = 0; k < lots.size(); k++) {
			for (int a : lots.get(k)) {
				r[a] = k;
			}
		}
		return r;
	}

	/** Vérifie les propriétés d'une transition ; renvoie la liste des écarts. */
	static List<String> check(ImplicationFates.Transition t) {
		List<String> err = new ArrayList<>();
		for (ImplicationFates.Before b : t.before) {
			if (b.fate == null) {
				err.add("no fate");
				continue;
			}
			for (ImplicationFates.After a : b.inh) {
				if (!b.cov.contains(a)) {
					err.add("inh without cov (Prop. 3)");
				}
			}
			switch (b.fate) {
			case PEX:
				if (b.absorbed.isEmpty() || !b.forced.containsAll(b.absorbed)) {
					err.add("Pex S not in force(P)");
				}
				int n = 0;
				for (ImplicationFates.After a : t.after) {
					ISet p = a.rule.getPremise();
					if (p.intersects(t.lot) && p.newDifference(t.lot).equals(b.rule.getPremise())) {
						n++;
					}
				}
				if (n != 1) {
					err.add("Pex target not unique: " + n);
				}
				break;
			case COV:
				if (b.cov.isEmpty()) {
					err.add("Cov without cov arc");
				}
				break;
			case DIS:
				if (!b.cov.isEmpty()) {
					err.add("Dis with cov arc");
				}
				if (b.spl == null || b.spl.size() < 2) {
					err.add("Dis with spl of size < 2");
				} else {
					ISet x = b.rule.getPremise().clone();
					boolean ch = true;
					while (ch) {
						ch = false;
						for (ImplicationFates.After a : b.spl) {
							if (x.containsAll(a.rule.getPremise()) && !x.containsAll(a.content)) {
								x.addAll(a.content);
								ch = true;
							}
						}
					}
					if (!x.containsAll(b.content)) {
						err.add("spl does not rebuild content");
					}
				}
				break;
			default:
				break;
			}
		}
		for (ImplicationFates.After a : t.after) {
			if (a.kind == null) {
				err.add("after without kind");
			}
		}
		return err;
	}

	public static void main(String[] args) throws InterruptedException {
		int nContexts = args.length > 0 ? Integer.parseInt(args[0]) : 2000;
		long seed = args.length > 1 ? Long.parseLong(args[1]) : 42L;

		// 1. exemple du papier : base {1,2,3,4}, lots {5,6} puis {7,8,9}
		IBinaryContext paper = paperContext(new LongArraySetFactory());
		List<int[]> lots = Arrays.asList(new int[] { 0, 1, 2, 3 }, new int[] { 4, 5 }, new int[] { 6, 7, 8 });
		int[] lotOf = lotIndex(lots, 9);
		for (ImplicationFates.Transition t : ImplicationFates.analyze(paper, lots, true)) {
			System.out.print(ImplicationFates.format(t, paper, lotOf));
			System.out.println("  check: " + check(t));
		}
		// ajout d'un seul attribut (Figure 1) : base {1,2,3,4}, lot {5}
		List<int[]> one = Arrays.asList(new int[] { 0, 1, 2, 3 }, new int[] { 4 });
		for (ImplicationFates.Transition t : ImplicationFates.analyze(paper, one, true)) {
			System.out.print(ImplicationFates.format(t, paper, null));
		}

		// 2. contextes aléatoires
		Random rnd = new Random(seed);
		int transitions = 0, bad = 0;
		int[] fates = new int[ImplicationFates.Fate.values().length];
		int[] kinds = new int[ImplicationFates.Kind.values().length];
		for (int k = 0; k < nContexts; k++) {
			int nAttr = 2 + rnd.nextInt(9);
			IBinaryContext ctx = DGIncrementalAudit.randomContext(rnd, 2 + rnd.nextInt(12), nAttr,
					0.2 + 0.55 * rnd.nextDouble(), new LongArraySetFactory());
			int[] order = DGIncrementalAudit.shuffledOrder(rnd, nAttr);
			List<int[]> l = new ArrayList<>();
			int i = 0;
			while (i < nAttr) {
				int len = Math.min(nAttr - i, 1 + rnd.nextInt(3));
				l.add(Arrays.copyOfRange(order, i, i + len));
				i += len;
			}
			if (l.size() < 2) {
				continue;
			}
			for (ImplicationFates.Transition t : ImplicationFates.analyze(ctx, l, rnd.nextBoolean())) {
				transitions++;
				List<String> err = check(t);
				if (!err.isEmpty()) {
					bad++;
					if (bad <= 3) {
						System.out.println("ERROR " + err + " ctx=" + ctx.getIntents());
					}
				}
				for (ImplicationFates.Before b : t.before) {
					fates[b.fate.ordinal()]++;
				}
				for (ImplicationFates.After a : t.after) {
					kinds[a.kind.ordinal()]++;
				}
			}
		}
		System.out.printf("random : %d transitions, %d with errors; fates %s = %s; kinds %s = %s%n", transitions,
				bad, Arrays.toString(ImplicationFates.Fate.values()), Arrays.toString(fates),
				Arrays.toString(ImplicationFates.Kind.values()), Arrays.toString(kinds));
	}
}
