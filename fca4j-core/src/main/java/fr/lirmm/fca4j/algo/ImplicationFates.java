/*
 * Copyright (c) 2026 LIRMM — BSD 3-Clause License
 * See LICENSE file in the project root for full license text.
 */
package fr.lirmm.fca4j.algo;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

import fr.lirmm.fca4j.core.IBinaryContext;
import fr.lirmm.fca4j.core.Implication;
import fr.lirmm.fca4j.iset.ISet;
import fr.lirmm.fca4j.iset.ISetFactory;

/**
 * Devenir des implications de la base de Duquenne-Guigues lors de l'ajout
 * d'attributs par lots (working document « Implication Chains », Déf. 9-14).
 *
 * <p>Pour une transition S0 → S1 (ajout du lot Y aux attributs M) :
 * <ul>
 * <li>chaque implication P ⇒ C de B(K_S0) reçoit un devenir :
 * <b>Pid</b> (P est encore pseudo-intent), <b>Pex+S</b> (P ∪ S est
 * pseudo-intent, ∅ ≠ S ⊆ Y), <b>Cov</b> (son contenu P ∪ C est inclus dans le
 * contenu d'une implication de B(K_S1)), <b>Dis</b> (dans aucun) ;</li>
 * <li>chaque implication de B(K_S1) non héritée (ni Pid ni Pex) est
 * <b>New∅</b>, <b>New_o</b> (prémisse ⊆ M), <b>New_Y</b> (prémisse ⊆ Y) ou
 * <b>New_m</b> (mixte) ;</li>
 * <li>arcs : <b>inh</b> r0 → r1 si P0 ⊆ P1, <b>cov</b> si C0 ⊆ C1 (contenus),
 * <b>spl</b> pour une implication Dis : un ensemble d'implications de B(K_S1)
 * qui, appliquées ensemble à P0, redonnent C0.</li>
 * </ul>
 *
 * <p>Remarques issues de la vérification empirique du papier :
 * <ul>
 * <li>Pid n'exige pas que P soit lot-stable (dans l'exemple du papier, {1} est
 * Pid bien que 5 et 6 soient forcés) ;</li>
 * <li>le S de Pex+S vérifie S ⊆ force(P), pas forcément S = force(P) ;</li>
 * <li>l'hyper-arc spl n'est pas unique : on retient le sous-ensemble minimal
 * pour l'inclusion obtenu en retirant, à rebours, les règles inutiles de la
 * trace du chaînage avant (convention, non canonique).</li>
 * </ul>
 * Les arcs inh et cov sont calculés exhaustivement selon la Déf. 10 ; les
 * figures du papier n'en dessinent qu'une partie.
 *
 * @author agutierr
 */
public class ImplicationFates {

	/** Devenir d'une implication de la base « avant ». */
	public enum Fate {
		PID, PEX, COV, DIS
	}

	/** Catégorie d'une implication de la base « après ». */
	public enum Kind {
		/** Héritée d'une implication Pid (même prémisse). */
		PID,
		/** Héritée d'une implication Pex (prémisse étendue par S ⊆ Y). */
		PEX,
		NEW_EMPTY, NEW_OLD, NEW_LOT, NEW_MIXED
	}

	/** Implication de la base « avant » et son devenir. */
	public static final class Before {
		public final Implication rule;
		/** Contenu P ∪ C (= fermeture de P dans K_S0). */
		public final ISet content;
		public Fate fate;
		/** Implication de B(K_S1) héritée (Pid, Pex), sinon null. */
		public After target;
		/** Pex : sous-ensemble S du lot absorbé par la prémisse. */
		public ISet absorbed;
		/** Lot forcé force(P) = P^{S1S1} ∩ Y. */
		public ISet forced;
		public final List<After> inh = new ArrayList<>();
		public final List<After> cov = new ArrayList<>();
		/** Dis : implications de B(K_S1) redonnant ensemble le contenu. */
		public List<After> spl;

		Before(Implication rule, ISet content) {
			this.rule = rule;
			this.content = content;
		}
	}

	/** Implication de la base « après » et sa catégorie. */
	public static final class After {
		public final Implication rule;
		public final ISet content;
		public Kind kind;
		/** Implication d'origine si héritée (Pid, Pex), sinon null. */
		public Before from;

		After(Implication rule, ISet content) {
			this.rule = rule;
			this.content = content;
		}
	}

	/** Une transition S0 → S1. */
	public static final class Transition {
		public final ISet oldAttributes;
		public final ISet lot;
		public final List<Before> before = new ArrayList<>();
		public final List<After> after = new ArrayList<>();

		Transition(ISet oldAttributes, ISet lot) {
			this.oldAttributes = oldAttributes;
			this.lot = lot;
		}

		/** @return le nombre d'implications « avant » ayant ce devenir. */
		public int count(Fate f) {
			int n = 0;
			for (Before b : before) {
				if (b.fate == f) {
					n++;
				}
			}
			return n;
		}

		/** @return le nombre d'implications « après » de cette catégorie. */
		public int count(Kind k) {
			int n = 0;
			for (After a : after) {
				if (a.kind == k) {
					n++;
				}
			}
			return n;
		}
	}

	/** Clé de hachage indépendante de l'implémentation d'ISet. */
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
		public int hashCode() {
			return hash;
		}

		@Override
		public boolean equals(Object o) {
			return o instanceof Key && ((Key) o).hash == hash && ((Key) o).set.equals(set);
		}
	}

	private ImplicationFates() {
	}

	private static ISet content(Implication r) {
		ISet c = r.getPremise().clone();
		c.addAll(r.getConclusion());
		return c;
	}

	/**
	 * Classe les implications d'une transition.
	 *
	 * @param b0            base de K_S0 (attributs de {@code oldAttributes})
	 * @param b1            base de K_S1 (attributs de {@code oldAttributes} ∪
	 *                      {@code lot})
	 * @param oldAttributes M
	 * @param lot           Y, disjoint de M
	 * @return la transition classée
	 */
	public static Transition classify(List<Implication> b0, List<Implication> b1, ISet oldAttributes, ISet lot) {
		return classify(b0, b1, oldAttributes, lot, 0);
	}

	/**
	 * Classe les implications d'une transition, en n'acceptant comme couvrantes
	 * (arc cov, devenir Cov) que les implications de support au moins
	 * {@code minCoverSupport}.
	 *
	 * <p>Une implication de support nul a pour contenu tous les attributs et
	 * couvre donc tout : avec {@code minCoverSupport = 1}, une implication qui
	 * n'est couverte que par de telles implications devient Dis (son contenu
	 * n'est porté par aucune implication observée).
	 *
	 * @param b0              base de K_S0
	 * @param b1              base de K_S1
	 * @param oldAttributes   M
	 * @param lot             Y, disjoint de M
	 * @param minCoverSupport support minimal d'une implication couvrante
	 * @return la transition classée
	 */
	public static Transition classify(List<Implication> b0, List<Implication> b1, ISet oldAttributes, ISet lot,
			int minCoverSupport) {
		Transition t = new Transition(oldAttributes, lot);
		Map<Key, After> byPremise = new HashMap<>();
		for (Implication r : b1) {
			After a = new After(r, content(r));
			t.after.add(a);
			byPremise.put(new Key(r.getPremise()), a);
		}
		// P2 \ Y -> implications de B1 dont la prémisse rencontre Y
		Map<Key, List<After>> byOldPart = new HashMap<>();
		for (After a : t.after) {
			ISet p = a.rule.getPremise();
			if (p.intersects(lot)) {
				byOldPart.computeIfAbsent(new Key(p.newDifference(lot)), k -> new ArrayList<>()).add(a);
			}
		}
		for (Implication r : b0) {
			Before b = new Before(r, content(r));
			t.before.add(b);
			ISet p0 = r.getPremise();
			// forced lot : P^{S1S1} ∩ Y, lu dans B1 par fermeture
			b.forced = closure(p0, t.after, null).newIntersect(lot);
			for (After a : t.after) {
				if (a.rule.getPremise().containsAll(p0)) {
					b.inh.add(a);
				}
				if (a.content.containsAll(b.content) && a.rule.getSupportSize() >= minCoverSupport) {
					b.cov.add(a);
				}
			}
			After same = byPremise.get(new Key(p0));
			if (same != null) {
				b.fate = Fate.PID;
				b.target = same;
				same.kind = Kind.PID;
				same.from = b;
				continue;
			}
			List<After> ext = byOldPart.get(new Key(p0));
			if (ext != null) {
				// unicité observée empiriquement ; on prend le premier
				After a = ext.get(0);
				b.fate = Fate.PEX;
				b.target = a;
				b.absorbed = a.rule.getPremise().newIntersect(lot);
				a.kind = Kind.PEX;
				a.from = b;
				continue;
			}
			if (!b.cov.isEmpty()) {
				b.fate = Fate.COV;
			} else {
				b.fate = Fate.DIS;
				b.spl = split(p0, b.content, t.after);
			}
		}
		for (After a : t.after) {
			if (a.kind != null) {
				continue;
			}
			ISet p = a.rule.getPremise();
			if (p.isEmpty()) {
				a.kind = Kind.NEW_EMPTY;
			} else if (!p.intersects(lot)) {
				a.kind = Kind.NEW_OLD;
			} else if (lot.containsAll(p)) {
				a.kind = Kind.NEW_LOT;
			} else {
				a.kind = Kind.NEW_MIXED;
			}
		}
		return t;
	}

	/**
	 * Fermeture de x par les implications {@code rules} (P ⊆ X) ; si
	 * {@code fired} n'est pas null, y enregistre les règles appliquées.
	 */
	private static ISet closure(ISet x0, List<After> rules, List<After> fired) {
		ISet x = x0.clone();
		boolean changed = true;
		while (changed) {
			changed = false;
			for (After a : rules) {
				if (x.containsAll(a.rule.getPremise()) && !x.containsAll(a.content)) {
					x.addAll(a.content);
					if (fired != null) {
						fired.add(a);
					}
					changed = true;
				}
			}
		}
		return x;
	}

	/**
	 * Hyper-arc spl : trace du chaînage avant de P0 dans B1, réduite à un
	 * sous-ensemble minimal pour l'inclusion qui redonne encore le contenu C0.
	 */
	private static List<After> split(ISet p0, ISet c0, List<After> b1) {
		List<After> fired = new ArrayList<>();
		closure(p0, b1, fired);
		for (int i = fired.size() - 1; i >= 0; i--) {
			After r = fired.remove(i);
			if (!closure(p0, fired, null).containsAll(c0)) {
				fired.add(i, r);
			}
		}
		return fired;
	}

	/**
	 * Analyse d'une suite de lots : les bases aux frontières de lots sont
	 * obtenues en une passe par {@link DGBasis_AttributeIncremental}.
	 *
	 * @param ctx      le contexte complet
	 * @param lots     lots.get(0) = attributs de base, puis les lots ajoutés
	 *                 successivement (disjoints)
	 * @param fast     active les options shortcuts et lazySaturation
	 * @return une transition par lot ajouté
	 * @throws InterruptedException si le thread est interrompu
	 */
	public static List<Transition> analyze(IBinaryContext ctx, List<int[]> lots, boolean fast)
			throws InterruptedException {
		return analyze(ctx, lots, fast, 0);
	}

	/**
	 * Comme {@link #analyze(IBinaryContext, List, boolean)}, avec un support
	 * minimal pour les implications couvrantes (voir
	 * {@link #classify(List, List, ISet, ISet, int)}).
	 *
	 * @param ctx             le contexte complet
	 * @param lots            lots.get(0) = attributs de base, puis les lots
	 * @param fast            active les options shortcuts et lazySaturation
	 * @param minCoverSupport support minimal d'une implication couvrante
	 * @return une transition par lot ajouté
	 * @throws InterruptedException si le thread est interrompu
	 */
	public static List<Transition> analyze(IBinaryContext ctx, List<int[]> lots, boolean fast, int minCoverSupport)
			throws InterruptedException {
		ISetFactory f = ctx.getFactory();
		int nAttr = ctx.getAttributeCount();
		DGBasis_AttributeIncremental inc = new DGBasis_AttributeIncremental(ctx, new int[0]).setShortcuts(fast)
				.setLazySaturation(fast);
		inc.init();
		ISet m = f.createSet(nAttr);
		for (int y : lots.get(0)) {
			inc.step(y);
			m.add(y);
		}
		List<Implication> prev = inc.getResult();
		List<Transition> res = new ArrayList<>();
		for (int k = 1; k < lots.size(); k++) {
			ISet lot = f.createSet(nAttr);
			for (int y : lots.get(k)) {
				inc.step(y);
				lot.add(y);
			}
			List<Implication> cur = inc.getResult();
			res.add(classify(prev, cur, m.clone(), lot, minCoverSupport));
			m.addAll(lot);
			prev = cur;
		}
		return res;
	}

	/**
	 * Provenance (Déf. 14) : numéros de lot des attributs de l'implication, sans
	 * doublon, par ordre croissant.
	 *
	 * @param r         l'implication
	 * @param lotOfAttr lotOfAttr[a] = numéro du lot de l'attribut a (0 = base)
	 * @return les lots rencontrés
	 */
	public static List<Integer> provenance(Implication r, int[] lotOfAttr) {
		List<Integer> l = new ArrayList<>();
		for (Iterator<Integer> it = content(r).iterator(); it.hasNext();) {
			int s = lotOfAttr[it.next()];
			if (!l.contains(s)) {
				l.add(s);
			}
		}
		Collections.sort(l);
		return l;
	}

	// ------------------------------------------------------------------ texte

	private static String names(ISet s, IBinaryContext ctx) {
		StringBuilder sb = new StringBuilder("{");
		int n = 0;
		for (Integer a : s.toList(Integer::compare)) {
			if (n == MAX_NAMES) {
				sb.append(",... +").append(s.cardinality() - MAX_NAMES);
				break;
			}
			if (n++ > 0) {
				sb.append(',');
			}
			if (ctx == null) {
				sb.append('#').append(a);
			} else {
				sb.append(ctx.getAttributeName(a));
			}
		}
		return sb.append('}').toString();
	}

	private static String rule(Implication r, IBinaryContext ctx) {
		return names(r.getPremise(), ctx) + "=>" + names(r.getConclusion(), ctx);
	}

	/** Nombre maximal d'arcs et d'attributs écrits par {@link #format}. */
	private static final int MAX_LISTED = 5, MAX_NAMES = 25;

	private static String rules(List<After> l, IBinaryContext ctx) {
		StringBuilder sb = new StringBuilder("[");
		for (int i = 0; i < l.size() && i < MAX_LISTED; i++) {
			if (i > 0) {
				sb.append(" ; ");
			}
			sb.append(rule(l.get(i).rule, ctx));
		}
		if (l.size() > MAX_LISTED) {
			sb.append(" ; ... +").append(l.size() - MAX_LISTED);
		}
		return sb.append(']').toString();
	}

	/**
	 * Rapport texte d'une transition. Les listes d'arcs sont tronquées à 5
	 * éléments et les ensembles à 25 attributs (une implication de support nul a
	 * pour contenu tous les attributs et couvre tout).
	 *
	 * @param t         la transition
	 * @param ctx       le contexte (noms d'attributs) ; null : attributs écrits
	 *                  par leur numéro {@code #i}
	 * @param lotOfAttr numéro de lot de chaque attribut (provenance), ou null
	 * @return le rapport
	 */
	public static String format(Transition t, IBinaryContext ctx, int[] lotOfAttr) {
		StringBuilder sb = new StringBuilder();
		sb.append("lot ").append(names(t.lot, ctx)).append(" : |B0|=").append(t.before.size()).append(" |B1|=")
				.append(t.after.size()).append(String.format(
						"  Pid=%d Pex=%d Cov=%d Dis=%d | New0=%d New_o=%d New_Y=%d New_m=%d%n", t.count(Fate.PID),
						t.count(Fate.PEX), t.count(Fate.COV), t.count(Fate.DIS), t.count(Kind.NEW_EMPTY),
						t.count(Kind.NEW_OLD), t.count(Kind.NEW_LOT), t.count(Kind.NEW_MIXED)));
		for (Before b : t.before) {
			sb.append(String.format("  %-24s %-4s", rule(b.rule, ctx), b.fate));
			if (b.fate == Fate.PEX) {
				sb.append("+").append(names(b.absorbed, ctx));
			}
			if (b.target != null) {
				sb.append(" -> ").append(rule(b.target.rule, ctx));
			}
			sb.append("  force=").append(names(b.forced, ctx));
			sb.append("  inh=").append(rules(b.inh, ctx));
			sb.append("  cov=").append(rules(b.cov, ctx));
			if (b.spl != null) {
				sb.append("  spl=").append(rules(b.spl, ctx));
			}
			sb.append('\n');
		}
		for (After a : t.after) {
			if (a.from != null) {
				continue;
			}
			sb.append(String.format("  NEW %-20s %-9s", rule(a.rule, ctx), a.kind));
			if (lotOfAttr != null) {
				List<Integer> p = provenance(a.rule, lotOfAttr);
				sb.append(" provenance=").append(p).append(p.size() > 1 ? " cross-step" : "");
			}
			sb.append('\n');
		}
		return sb.toString();
	}
}
