/*
 * Copyright (c) 2026 LIRMM — BSD 3-Clause License
 * See LICENSE file in the project root for full license text.
 */
package fr.lirmm.fca4j.algo;

import java.util.List;
import java.util.Random;
import java.util.TreeSet;

import fr.lirmm.fca4j.core.BinaryContext;
import fr.lirmm.fca4j.core.IBinaryContext;
import fr.lirmm.fca4j.core.Implication;
import fr.lirmm.fca4j.iset.ISetFactory;
import fr.lirmm.fca4j.iset.roaringbitmap.RoaringBitMapFactory;
import fr.lirmm.fca4j.iset.std.ArrayListSetFactory;
import fr.lirmm.fca4j.iset.std.BitSetFactory;
import fr.lirmm.fca4j.iset.std.BoolArrayFactory;
import fr.lirmm.fca4j.iset.std.IntArrayFactory;
import fr.lirmm.fca4j.iset.std.LongArraySetFactory;
import fr.lirmm.fca4j.iset.std.SparseBitSetFactory;

/**
 * Validation de {@link DGBasis_AttributeIncremental} : même ensemble de
 * prémisses et de conclusions que {@link LinCbO} sur des contextes aléatoires,
 * pour toutes les fabriques d'ISet et des ordres d'attributs aléatoires ; puis
 * mesure des étapes sur un contexte plus gros.
 *
 * <pre>
 * java fr.lirmm.fca4j.algo.DGIncrementalAudit [nContexts] [seed]
 * </pre>
 */
public class DGIncrementalAudit {

	static IBinaryContext randomContext(Random rnd, int nObj, int nAttr, double p, ISetFactory f) {
		BinaryContext c = new BinaryContext(nObj, nAttr, "rnd", f);
		for (int a = 0; a < nAttr; a++) {
			c.addAttributeName("a" + a);
		}
		for (int o = 0; o < nObj; o++) {
			c.addObjectName("o" + o);
			for (int a = 0; a < nAttr; a++) {
				if (rnd.nextDouble() < p) {
					c.set(o, a, true);
				}
			}
		}
		return c;
	}

	/** Signature canonique d'une base : "premisse=>conclusion" triés. */
	static TreeSet<String> signature(List<Implication> basis) {
		TreeSet<String> s = new TreeSet<>();
		for (Implication i : basis) {
			s.add(i.getPremise().toList(Integer::compare) + "=>" + i.getConclusion().toList(Integer::compare));
		}
		return s;
	}

	static int[] shuffledOrder(Random rnd, int n) {
		int[] o = new int[n];
		for (int i = 0; i < n; i++) {
			o[i] = i;
		}
		for (int i = n - 1; i > 0; i--) {
			int j = rnd.nextInt(i + 1);
			int t = o[i];
			o[i] = o[j];
			o[j] = t;
		}
		return o;
	}

	public static void main(String[] args) {
		int nContexts = args.length > 0 ? Integer.parseInt(args[0]) : 3000;
		long seed = args.length > 1 ? Long.parseLong(args[1]) : 42L;
		Random rnd = new Random(seed);
		ISetFactory[] factories = { new BitSetFactory(), new LongArraySetFactory(), new RoaringBitMapFactory(),
				new SparseBitSetFactory(), new IntArrayFactory(), new ArrayListSetFactory(), new BoolArrayFactory() };

		int ok = 0, ko = 0;
		for (int k = 0; k < nContexts; k++) {
			ISetFactory f = factories[k % factories.length];
			int nObj = 2 + rnd.nextInt(14);
			int nAttr = 1 + rnd.nextInt(10);
			double p = 0.2 + 0.55 * rnd.nextDouble();
			IBinaryContext ctx = randomContext(rnd, nObj, nAttr, p, f);
			LinCbO ref = new LinCbO(ctx);
			ref.run();
			int[] order = shuffledOrder(rnd, nAttr);
			TreeSet<String> sr = signature(ref.getResult());
			boolean same = true;
			String bad = null;
			for (int v = 0; v < 4 && same; v++) {
				DGBasis_AttributeIncremental inc = new DGBasis_AttributeIncremental(ctx, order)
						.setShortcuts((v & 1) != 0).setLazySaturation((v & 2) != 0);
				inc.run();
				TreeSet<String> si = signature(inc.getResult());
				if (!sr.equals(si)) {
					same = false;
					bad = "shortcuts=" + ((v & 1) != 0) + " lazy=" + ((v & 2) != 0) + " : " + si;
				}
			}
			if (same) {
				ok++;
			} else {
				ko++;
				if (ko <= 3) {
					System.out.println("MISMATCH factory=" + f.name() + " ctx=" + ctx.getIntents());
					System.out.println("  LinCbO : " + sr);
					System.out.println("  " + bad);
				}
			}
		}
		System.out.printf("equivalence LinCbO / incremental x {shortcuts off,on} x {lazy off,on} : %d ok, %d ko (%d contexts, %d factories)%n", ok, ko,
				nContexts, factories.length);

		// mesure sur un contexte plus gros
		IBinaryContext big = randomContext(new Random(seed), 200, 30, 0.3, new LongArraySetFactory());
		long t0 = System.nanoTime();
		LinCbO ref = new LinCbO(big);
		ref.run();
		long t1 = System.nanoTime();
		TreeSet<String> sigRef = signature(ref.getResult());
		System.out.printf("big 200x30 p=0.3 : |DG|=%d LinCbO=%.1fms%n", ref.getResult().size(), (t1 - t0) / 1e6);
		DGBasis_AttributeIncremental last = null;
		for (int v = 0; v < 4; v++) {
			boolean sc = (v & 1) != 0, lazy = (v & 2) != 0;
			long t = System.nanoTime();
			DGBasis_AttributeIncremental inc = new DGBasis_AttributeIncremental(big).setShortcuts(sc)
					.setLazySaturation(lazy);
			inc.run();
			System.out.printf("  incremental shortcuts=%-5b lazy=%-5b : %.1fms same=%b |intents|=%d%n", sc, lazy,
					(System.nanoTime() - t) / 1e6, sigRef.equals(signature(inc.getResult())), inc.getIntents().size());
			last = inc;
		}
		System.out.println("steps (shortcuts + lazy):");
		for (DGBasis_AttributeIncremental.StepStats s : last.getStepStats()) {
			System.out.println("  " + s);
		}
	}
}
