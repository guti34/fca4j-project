/*
 * Copyright (c) 2026 LIRMM — BSD 3-Clause License
 * See LICENSE file in the project root for full license text.
 */
package fr.lirmm.fca4j.algo;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.PriorityQueue;

import fr.lirmm.fca4j.core.IBinaryContext;
import fr.lirmm.fca4j.core.Implication;
import fr.lirmm.fca4j.iset.ISet;
import fr.lirmm.fca4j.iset.ISetFactory;

/**
 * Base de Duquenne-Guigues construite attribut par attribut (cadre
 * d'Obiedkov &amp; Duquenne 2007), version de référence non optimisée destinée à
 * la mesure des coûts et au suivi des implications d'une étape à l'autre.
 *
 * <p>Une étape x → y (ajout de l'attribut y aux attributs déjà traités) :
 * <ol>
 * <li>candidats : P pour tout x-pseudo-intent P ; P∪{y} si P est y-modifié ;
 * B pour tout x-intent B y-modifié ; B∪{y} pour tout x-intent B y-stable ;</li>
 * <li>file de priorité par cardinalité croissante : on retire X, on calcule
 * X• = L•(X) (fermeture par les implications déjà trouvées dont la prémisse est
 * strictement incluse) ; si X• ≠ X on réinsère X•, sinon X est pseudo-intent de
 * K_y ssi X ≠ X^{yy} ;</li>
 * <li>y-intents : B si B est y-stable, B∪{y} si B∪{y} est fermé.</li>
 * </ol>
 * La saturation L• (étape 2) est indispensable : sans elle, certains
 * pseudo-intents de K_y, dont la trace sur M_x n'est ni un x-intent ni un
 * x-pseudo-intent, sont manqués.
 *
 * <p>Coût mémoire : tous les intents (le treillis) sont conservés avec leurs
 * extensions. Les ensembles d'attributs sont indexés dans la numérotation du
 * contexte d'origine ; aucun ensemble {@code java.util.BitSet} n'est utilisé,
 * tout passe par la fabrique {@link ISetFactory} du contexte.
 *
 * @author agutierr
 */
public class DGBasis_AttributeIncremental implements AbstractAlgo<List<Implication>> {

	/** Générateur dont est issu un pseudo-intent (avant saturation L•). */
	public enum Origin {
		/** x-pseudo-intent P conservé tel quel. */
		PSEUDO,
		/** P ∪ {y}, P x-pseudo-intent y-modifié. */
		PSEUDO_PLUS_Y,
		/** x-intent B y-modifié. */
		INTENT_MODIFIED,
		/** B ∪ {y}, B x-intent y-stable. */
		INTENT_PLUS_Y
	}

	/** Intent ou pseudo-intent courant, avec son extension. */
	public static final class Node {
		final ISet attrs;
		final ISet extent;
		final int card;
		/** Fermeture (pseudo-intents seulement). */
		ISet closure;
		/** Générateur d'origine (pseudo-intents seulement). */
		Origin origin;
		/** Ensemble de l'étape précédente ayant produit le candidat. */
		ISet source;
		/** Vrai si la saturation L• a modifié le candidat. */
		boolean saturated;

		Node(ISet attrs, ISet extent) {
			this.attrs = attrs;
			this.extent = extent;
			this.card = attrs.cardinality();
		}

		public ISet getAttributes() { return attrs; }
		public ISet getExtent() { return extent; }
		public ISet getClosure() { return closure; }
		public Origin getOrigin() { return origin; }
		public ISet getSource() { return source; }
		public boolean isSaturated() { return saturated; }
	}

	/** Mesures d'une étape. */
	public static final class StepStats {
		public int attribute;
		public int intentsBefore, pseudoBefore;
		public int candidates, pops, requeued, duplicates;
		public int intentsAfter, pseudoAfter;
		public final int[] byOrigin = new int[Origin.values().length];
		public int saturatedHits;
		/** Raccourcis : pseudo-intents stables acceptés sans L•, candidats fermés écartés sans L•. */
		public int certain, closedSkipped;
		public long nanosCandidates, nanosQueue, nanosIntents;

		public long nanos() { return nanosCandidates + nanosQueue + nanosIntents; }

		@Override
		public String toString() {
			return String.format(
					"attr=%d I:%d->%d PI:%d->%d cand=%d pops=%d requeued=%d dup=%d certain=%d closedSkip=%d "
							+ "orig[pi=%d pi+y=%d int=%d int+y=%d sat=%d] t=%.3fms (cand %.3f, queue %.3f, int %.3f)",
					attribute, intentsBefore, intentsAfter, pseudoBefore, pseudoAfter, candidates, pops, requeued,
					duplicates, certain, closedSkipped, byOrigin[0], byOrigin[1], byOrigin[2], byOrigin[3],
					saturatedHits, nanos() / 1e6,
					nanosCandidates / 1e6, nanosQueue / 1e6, nanosIntents / 1e6);
		}
	}

	/** Candidat en file. */
	private static final class Cand {
		final ISet attrs;
		final ISet extent;
		final int card;
		final Origin origin;
		final ISet source;
		final boolean saturated;
		/** Pseudo-intent connu d'avance (x-pseudo-intent y-stable). */
		final boolean certain;

		Cand(ISet attrs, ISet extent, Origin origin, ISet source, boolean saturated) {
			this(attrs, extent, origin, source, saturated, false);
		}

		Cand(ISet attrs, ISet extent, Origin origin, ISet source, boolean saturated, boolean certain) {
			this.attrs = attrs;
			this.extent = extent;
			this.card = attrs.cardinality();
			this.origin = origin;
			this.source = source;
			this.saturated = saturated;
			this.certain = certain;
		}
	}

	/**
	 * Clé de hachage indépendante de l'implémentation d'ISet (certaines
	 * implémentations ont un hashCode d'identité) ; l'égalité délègue à
	 * {@link ISet#equals}.
	 */
	private static final class Key {
		final ISet set;
		final int hash;

		Key(ISet set) {
			this.set = set;
			int h = 1;
			for (Iterator<Integer> it = set.iterator(); it.hasNext();) {
				h = 31 * h + it.next();
			}
			this.hash = h;
		}

		@Override
		public int hashCode() { return hash; }

		@Override
		public boolean equals(Object o) {
			return o instanceof Key && ((Key) o).hash == hash && ((Key) o).set.equals(set);
		}
	}

	private final IBinaryContext ctx;
	private final ISetFactory factory;
	private final int nAttr, nObj;
	private final int[] order;

	private int[] processed;
	private int nProcessed;
	private List<Node> intents;
	private List<Node> pseudos;
	private final List<StepStats> stats = new ArrayList<>();
	private boolean interrupted;
	private boolean shortcuts;
	private boolean lazySaturation;

	/**
	 * @param ctx   le contexte
	 * @param order ordre d'ajout des attributs (permutation, éventuellement
	 *              partielle, de 0..n-1) ; {@code null} = ordre naturel
	 */
	public DGBasis_AttributeIncremental(IBinaryContext ctx, int[] order) {
		this.ctx = ctx;
		this.factory = ctx.getFactory();
		this.nAttr = ctx.getAttributeCount();
		this.nObj = ctx.getObjectCount();
		if (order == null) {
			order = new int[nAttr];
			for (int i = 0; i < nAttr; i++) {
				order[i] = i;
			}
		}
		this.order = order;
		init();
	}

	public DGBasis_AttributeIncremental(IBinaryContext ctx) {
		this(ctx, null);
	}

	/**
	 * Active deux raccourcis qui évitent la saturation L• :
	 * <ul>
	 * <li>un x-pseudo-intent y-stable reste pseudo-intent de K_y : accepté
	 * directement (vérifié sur 67 253 x-pseudo-intents de contextes aléatoires,
	 * dont 32 705 y-stables, aucun contre-exemple) ;</li>
	 * <li>un candidat fermé (X = X^{yy}) est L•-fermé et n'est pas
	 * pseudo-fermé : écarté après le seul test de fermeture.</li>
	 * </ul>
	 * Désactivé par défaut (version de référence).
	 *
	 * @param shortcuts true pour activer
	 * @return this
	 */
	public DGBasis_AttributeIncremental setShortcuts(boolean shortcuts) {
		this.shortcuts = shortcuts;
		return this;
	}

	/**
	 * Saturation paresseuse : L•(X) s'arrête à la première implication violée et
	 * renvoie X ∪ P'' ; l'ensemble obtenu repasse par la file (dédoublonnage,
	 * ordre de cardinalité) et y sera saturé à son tour. Le résultat est le même
	 * (L• est une fermeture, et quand un ensemble Z est retiré de la file L
	 * contient toutes les prémisses de cardinalité &lt; |Z|) ; on évite de
	 * saturer complètement des ensembles dont la saturation est déjà connue.
	 *
	 * @param lazy true pour activer
	 * @return this
	 */
	public DGBasis_AttributeIncremental setLazySaturation(boolean lazy) {
		this.lazySaturation = lazy;
		return this;
	}

	/** Remet l'état à M = ∅ : un seul intent (∅, G), aucun pseudo-intent. */
	public final void init() {
		processed = new int[nAttr];
		nProcessed = 0;
		ISet all = factory.createSet(nObj);
		all.fill(nObj);
		intents = new ArrayList<>();
		intents.add(new Node(factory.createSet(nAttr), all));
		pseudos = new ArrayList<>();
		stats.clear();
		interrupted = false;
	}

	@Override
	public void run() {
		init();
		try {
			for (int y : order) {
				step(y);
			}
		} catch (InterruptedException e) {
			interrupted = true;
		}
	}

	/** Intent de l'ensemble d'objets E, restreint aux attributs traités. */
	private ISet intentOf(ISet extent) {
		ISet r = factory.createSet(nAttr);
		for (int i = 0; i < nProcessed; i++) {
			int m = processed[i];
			if (ctx.getExtent(m).containsAll(extent)) {
				r.add(m);
			}
		}
		return r;
	}

	/**
	 * Ajoute l'attribut y aux attributs traités et met à jour intents et base.
	 *
	 * @param y numéro d'attribut dans le contexte
	 * @return les mesures de l'étape
	 * @throws InterruptedException si le thread est interrompu
	 */
	public StepStats step(int y) throws InterruptedException {
		StepStats st = new StepStats();
		st.attribute = y;
		st.intentsBefore = intents.size();
		st.pseudoBefore = pseudos.size();
		ISet extY = ctx.getExtent(y);
		processed[nProcessed++] = y;

		// 1. candidats
		long t0 = System.nanoTime();
		PriorityQueue<Cand> queue = new PriorityQueue<>(Comparator.comparingInt((Cand c) -> c.card));
		// ensembles déjà mis en file : chaque ensemble n'est traité qu'une fois
		HashSet<Key> seen = new HashSet<>();
		for (Node p : pseudos) {
			boolean modified = extY.containsAll(p.extent);
			offer(queue, seen, st, new Cand(p.attrs, p.extent, Origin.PSEUDO, p.attrs, false, shortcuts && !modified));
			if (modified) {
				ISet a = p.attrs.clone();
				a.add(y);
				offer(queue, seen, st, new Cand(a, p.extent, Origin.PSEUDO_PLUS_Y, p.attrs, false));
			}
		}
		for (Node b : intents) {
			if (extY.containsAll(b.extent)) {
				offer(queue, seen, st, new Cand(b.attrs, b.extent, Origin.INTENT_MODIFIED, b.attrs, false));
			} else {
				ISet a = b.attrs.clone();
				a.add(y);
				offer(queue, seen, st, new Cand(a, b.extent.newIntersect(extY), Origin.INTENT_PLUS_Y, b.attrs, false));
			}
		}
		st.candidates = queue.size();
		long t1 = System.nanoTime();

		// 2. saturation L• et test de pseudo-fermeture, par cardinalité croissante
		List<Node> newPseudos = new ArrayList<>();
		while (!queue.isEmpty()) {
			if (Thread.interrupted()) {
				throw new InterruptedException("interrupted by user");
			}
			Cand c = queue.poll();
			st.pops++;
			ISet closure = null;
			if (shortcuts) {
				closure = intentOf(c.extent);
				if (c.certain) {
					st.certain++;
					addPseudo(c, closure, newPseudos, st);
					continue;
				}
				if (closure.equals(c.attrs)) {
					st.closedSkipped++;
					continue;
				}
			}
			ISet x = lBullet(c.attrs, c.card, newPseudos);
			if (x != null) {
				// X• ≠ X : extension de X• = ext(X) ∩ ext des attributs ajoutés
				ISet e = c.extent.clone();
				ISet added = x.newDifference(c.attrs);
				for (Iterator<Integer> it = added.iterator(); it.hasNext();) {
					e.retainAll(ctx.getExtent(it.next()));
				}
				if (offer(queue, seen, st, new Cand(x, e, c.origin, c.source, true))) {
					st.requeued++;
				}
				continue;
			}
			if (closure == null) {
				closure = intentOf(c.extent);
			}
			if (!closure.equals(c.attrs)) {
				addPseudo(c, closure, newPseudos, st);
			}
		}
		long t2 = System.nanoTime();

		// 3. y-intents
		List<Node> newIntents = new ArrayList<>(intents.size() * 2);
		for (Node b : intents) {
			if (!extY.containsAll(b.extent)) {
				newIntents.add(b); // y-stable : B reste intent
			}
			ISet e = b.extent.newIntersect(extY);
			ISet a = b.attrs.clone();
			a.add(y);
			if (intentOf(e).equals(a)) {
				newIntents.add(new Node(a, e));
			}
		}
		long t3 = System.nanoTime();

		pseudos = newPseudos;
		intents = newIntents;
		st.intentsAfter = intents.size();
		st.pseudoAfter = pseudos.size();
		st.nanosCandidates = t1 - t0;
		st.nanosQueue = t2 - t1;
		st.nanosIntents = t3 - t2;
		stats.add(st);
		return st;
	}

	/**
	 * Met c en file sauf si le même ensemble y a déjà été mis (en attente ou déjà
	 * traité) ; dans ce cas compte un doublon.
	 *
	 * @return true si c a été mis en file
	 */
	private static boolean offer(PriorityQueue<Cand> queue, HashSet<Key> seen, StepStats st, Cand c) {
		if (seen.add(new Key(c.attrs))) {
			queue.add(c);
			return true;
		}
		st.duplicates++;
		return false;
	}

	private void addPseudo(Cand c, ISet closure, List<Node> newPseudos, StepStats st) {
		Node n = new Node(c.attrs, c.extent);
		n.closure = closure;
		n.origin = c.origin;
		n.source = c.source;
		n.saturated = c.saturated;
		newPseudos.add(n);
		st.byOrigin[c.origin.ordinal()]++;
		if (c.saturated) {
			st.saturatedHits++;
		}
	}

	/**
	 * L•(X) : applique P → P'' tant que P ⊊ X. {@code L} est trié par
	 * cardinalité de prémisse croissante (ordre de découverte), ce qui permet
	 * d'arrêter le parcours dès que |P| ≥ |X|.
	 *
	 * @return le nouvel ensemble si X a été agrandi, {@code null} si X est
	 *         L•-fermé
	 */
	private ISet lBullet(ISet x0, int card0, List<Node> L) {
		ISet x = null;
		int card = card0;
		boolean changed = true;
		while (changed) {
			changed = false;
			ISet cur = (x == null) ? x0 : x;
			for (Node p : L) {
				if (p.card >= card) {
					break;
				}
				if (cur.containsAll(p.attrs) && !cur.containsAll(p.closure)) {
					if (x == null) {
						x = x0.clone();
						cur = x;
					}
					x.addAll(p.closure);
					if (lazySaturation) {
						return x; // un seul pas : la file fera le reste
					}
					card = x.cardinality();
					changed = true;
				}
			}
		}
		return x;
	}

	/** @return la base courante (conclusion réduite, support = extension). */
	@Override
	public List<Implication> getResult() {
		if (interrupted) {
			return null;
		}
		List<Implication> res = new ArrayList<>(pseudos.size());
		for (Node p : pseudos) {
			res.add(new Implication(p.attrs.clone(), p.closure, p.extent.clone()));
		}
		return res;
	}

	/** @return les pseudo-intents courants, avec origine et source. */
	public List<Node> getPseudoIntents() {
		return Collections.unmodifiableList(pseudos);
	}

	/** @return les intents courants (treillis de K_x). */
	public List<Node> getIntents() {
		return Collections.unmodifiableList(intents);
	}

	/** @return les mesures des étapes effectuées. */
	public List<StepStats> getStepStats() {
		return Collections.unmodifiableList(stats);
	}

	@Override
	public String getDescription() {
		return "DG basis, attribute-incremental (Obiedkov-Duquenne, reference version)";
	}
}
