/*
 * Copyright (c) 2026 LIRMM — BSD 3-Clause License
 * See LICENSE file in the project root for full license text.
 */
package fr.lirmm.fca4j.util;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import fr.lirmm.fca4j.core.IBinaryContext;
import fr.lirmm.fca4j.core.RCAFamily;
import fr.lirmm.fca4j.core.RCAFamily.FRContext;
import fr.lirmm.fca4j.core.RCAFamily.FormalContext;
import fr.lirmm.fca4j.core.RCAFamily.RelationalContext;
import fr.lirmm.fca4j.core.operator.MyScalingOperatorFactory;
import fr.lirmm.fca4j.iset.ISet;

/**
 * Comparaison de deux familles RCA ({@link RCAFamily}).
 *
 * <p>Deux services :
 * <ul>
 * <li>{@link #equals(RCAFamily, RCAFamily)} : égalité, arrêt à la première
 * différence ;</li>
 * <li>{@link #compare(RCAFamily, RCAFamily)} : rapport complet des différences
 * ({@link Report}), lisible via {@link Report#toString()} ou exploitable par
 * programme via {@link Report#getDifferences()}.</li>
 * </ul>
 *
 * <p>Ce qui est comparé :
 * <ul>
 * <li>la structure : contextes formels (sommets du graphe), contextes
 * relationnels (arcs), source et cible de chaque relation ;</li>
 * <li>les opérateurs de scaling associés à chaque relation ;</li>
 * <li>le contenu de chaque contexte présent des deux côtés : objets,
 * attributs (avec distinction natif / relationnel pour les contextes formels)
 * et incidence.</li>
 * </ul>
 *
 * <p>La comparaison se fait <b>par nom</b> : contextes, objets et attributs
 * sont appariés par leur nom, pas par leur indice. Deux familles qui ne
 * diffèrent que par l'ordre des contextes, des objets ou des attributs sont
 * donc égales, sauf si {@link Options#checkOrder(boolean)} est activé.
 * Les contextes relationnels sont appariés par nom de relation puis par
 * opérateur ; si une relation n'a, de chaque côté, qu'un seul contexte non
 * apparié, ces deux contextes sont comparés entre eux et la différence est
 * signalée comme un changement d'opérateur.
 *
 * <p>Les noms en double dans un contexte (objets ou attributs) sont signalés
 * ({@link Kind#DUPLICATE_NAME}) ; seule la première occurrence participe
 * alors à l'appariement et à la comparaison de l'incidence.
 *
 * <p>Les ordres de concepts éventuellement attachés aux contextes formels
 * ({@link FormalContext#getOrder()}) ne sont pas comparés.
 *
 * <p>La classe compare aussi deux contextes binaires isolés
 * ({@link #compare(IBinaryContext, IBinaryContext)}) et recherche un contexte,
 * ou le contexte le plus proche, à l'intérieur d'une famille
 * ({@link #findContext(RCAFamily, IBinaryContext, Options)}).
 *
 * <p>Utilisable en ligne de commande via la commande COMPARE (fca4j-command).
 */
public final class RCAFamilyComparator {

    /** Nature d'une différence. */
    public enum Kind {
        /** Noms de famille différents (si {@link Options#checkFamilyName}). */
        FAMILY_NAME,
        /** Contexte formel présent d'un seul côté. */
        FORMAL_CONTEXT,
        /** Contexte relationnel présent d'un seul côté. */
        RELATIONAL_CONTEXT,
        /** Même relation, contexte formel source différent. */
        SOURCE,
        /** Même relation, contexte formel cible différent. */
        TARGET,
        /** Même relation, opérateur de scaling différent. */
        OPERATOR,
        /** Objet présent d'un seul côté. */
        OBJECT,
        /** Attribut présent d'un seul côté. */
        ATTRIBUTE,
        /** Attribut natif d'un côté, relationnel de l'autre. */
        ATTRIBUTE_KIND,
        /** Croix (objet, attribut) présente d'un seul côté. */
        INCIDENCE,
        /** Même élément à des positions différentes (si {@link Options#checkOrder}). */
        ORDER,
        /** Nom présent plusieurs fois dans un même contexte. */
        DUPLICATE_NAME
    }

    /** Côté concerné par une différence. */
    public enum Side {
        /** Élément présent seulement dans la première famille. */
        A,
        /** Élément présent seulement dans la seconde famille. */
        B,
        /** Élément présent des deux côtés, mais avec des valeurs différentes. */
        BOTH
    }

    /** Emplacement des différences globales de la famille. */
    public static final String LOC_FAMILY = "family";
    /** Emplacement des différences de structure (graphe, opérateurs). */
    public static final String LOC_STRUCTURE = "structure";
    /** Préfixe d'emplacement d'un contexte formel. */
    public static final String LOC_FC = "FC:";
    /** Préfixe d'emplacement d'un contexte relationnel. */
    public static final String LOC_RC = "RC:";
    /** Préfixe d'emplacement d'un contexte isolé (comparaison de deux contextes). */
    public static final String LOC_CTX = "CTX:";

    private RCAFamilyComparator() {
    }

    // =====================================================================
    // Options
    // =====================================================================

    /** Options de comparaison (style fluent). */
    public static final class Options {
        private boolean checkFamilyName = false;
        private boolean checkOrder = false;
        private int maxDetails = 20;

        /**
         * Compare aussi les noms des familles (désactivé par défaut).
         *
         * @param value true pour comparer les noms
         * @return this
         */
        public Options checkFamilyName(boolean value) {
            this.checkFamilyName = value;
            return this;
        }

        /**
         * Exige aussi le même ordre des contextes, objets et attributs
         * (désactivé par défaut).
         *
         * @param value true pour vérifier l'ordre
         * @return this
         */
        public Options checkOrder(boolean value) {
            this.checkOrder = value;
            return this;
        }

        /**
         * Nombre maximal de différences détaillées par emplacement et par
         * nature dans le rapport ; les suivantes sont seulement comptées.
         * Une valeur &lt;= 0 supprime la limite. Défaut : 20.
         *
         * @param value le nombre maximal de lignes détaillées
         * @return this
         */
        public Options maxDetails(int value) {
            this.maxDetails = value;
            return this;
        }

        public boolean isCheckFamilyName() {
            return checkFamilyName;
        }

        public boolean isCheckOrder() {
            return checkOrder;
        }

        public int getMaxDetails() {
            return maxDetails;
        }
    }

    // =====================================================================
    // Difference
    // =====================================================================

    /** Une différence élémentaire. */
    public static final class Difference {
        private final Kind kind;
        private final Side side;
        private final String location;
        private final String message;

        Difference(Kind kind, Side side, String location, String message) {
            this.kind = kind;
            this.side = side;
            this.location = location;
            this.message = message;
        }

        public Kind getKind() {
            return kind;
        }

        public Side getSide() {
            return side;
        }

        /**
         * @return {@link #LOC_FAMILY}, {@link #LOC_STRUCTURE},
         *         {@link #LOC_FC}+nom ou {@link #LOC_RC}+nom
         */
        public String getLocation() {
            return location;
        }

        public String getMessage() {
            return message;
        }

        @Override
        public String toString() {
            return "[" + kind + "] " + location + " : " + message;
        }
    }

    // =====================================================================
    // Report
    // =====================================================================

    /** Rapport de comparaison. */
    public static final class Report {
        private final String heading;
        private final String nameA;
        private final String nameB;
        private final String sizeA;
        private final String sizeB;
        private final int maxDetails;
        private final boolean failFast;

        private final List<Difference> differences = new ArrayList<>();
        private final EnumMap<Kind, Integer> counts = new EnumMap<>(Kind.class);
        private final Map<String, String> titles = new HashMap<>();
        private final Map<String, Integer> listed = new HashMap<>();
        /** emplacement -> (nature -> nombre de différences non détaillées) */
        private final Map<String, EnumMap<Kind, Integer>> omitted = new LinkedHashMap<>();
        private int total;

        Report(RCAFamily a, RCAFamily b, Options opt, boolean failFast) {
            this("RCA family comparison", a.getName(), familySize(a), b.getName(), familySize(b), opt, failFast);
        }

        Report(IBinaryContext a, IBinaryContext b, Options opt, boolean failFast) {
            this("formal context comparison", a.getName(), dim(a), b.getName(), dim(b), opt, failFast);
        }

        private Report(String heading, String nameA, String sizeA, String nameB, String sizeB, Options opt,
                boolean failFast) {
            this.heading = heading;
            this.nameA = nameA;
            this.nameB = nameB;
            this.sizeA = sizeA;
            this.sizeB = sizeB;
            this.maxDetails = opt.getMaxDetails();
            this.failFast = failFast;
        }

        private static String familySize(RCAFamily f) {
            return f.getFormalContexts().size() + " formal / " + f.getRelationalContexts().size()
                    + " relational contexts";
        }

        void add(Kind kind, Side side, String location, String message) {
            total++;
            Integer c = counts.get(kind);
            counts.put(kind, c == null ? 1 : c + 1);
            if (failFast)
                throw StopException.INSTANCE;
            String key = location + '\u0000' + kind;
            Integer n = listed.get(key);
            int nb = n == null ? 0 : n;
            if (maxDetails <= 0 || nb < maxDetails) {
                listed.put(key, nb + 1);
                differences.add(new Difference(kind, side, location, message));
            } else {
                EnumMap<Kind, Integer> m = omitted.get(location);
                if (m == null) {
                    m = new EnumMap<>(Kind.class);
                    omitted.put(location, m);
                }
                Integer o = m.get(kind);
                m.put(kind, o == null ? 1 : o + 1);
            }
        }

        void title(String location, String title) {
            titles.put(location, title);
        }

        /** @return true si aucune différence n'a été trouvée */
        public boolean isIdentical() {
            return total == 0;
        }

        /** @return le nombre total de différences, détaillées ou non */
        public int getDifferenceCount() {
            return total;
        }

        /**
         * @param kind une nature de différence
         * @return le nombre de différences de cette nature, détaillées ou non
         */
        public int getCount(Kind kind) {
            Integer c = counts.get(kind);
            return c == null ? 0 : c;
        }

        /** @return les différences détaillées, dans l'ordre de détection */
        public List<Difference> getDifferences() {
            return Collections.unmodifiableList(differences);
        }

        /**
         * @param kind une nature de différence
         * @return les différences détaillées de cette nature
         */
        public List<Difference> getDifferences(Kind kind) {
            List<Difference> list = new ArrayList<>();
            for (Difference d : differences)
                if (d.kind == kind)
                    list.add(d);
            return list;
        }

        /** Rapport textuel, groupé par emplacement. */
        @Override
        public String toString() {
            StringBuilder sb = new StringBuilder();
            sb.append(heading).append('\n');
            sb.append("  A: ").append(nameA).append(" (").append(sizeA).append(")\n");
            sb.append("  B: ").append(nameB).append(" (").append(sizeB).append(")\n");
            if (isIdentical()) {
                sb.append("Result: IDENTICAL\n");
                return sb.toString();
            }
            sb.append("Result: ").append(total).append(" difference(s)\n");
            sb.append("Summary:");
            for (Map.Entry<Kind, Integer> e : counts.entrySet())
                sb.append(' ').append(e.getKey()).append('=').append(e.getValue());
            sb.append('\n');

            // regroupement par emplacement, dans l'ordre de première apparition
            LinkedHashMap<String, List<Difference>> byLoc = new LinkedHashMap<>();
            for (Difference d : differences) {
                List<Difference> l = byLoc.get(d.location);
                if (l == null) {
                    l = new ArrayList<>();
                    byLoc.put(d.location, l);
                }
                l.add(d);
            }
            for (String loc : omitted.keySet())
                if (!byLoc.containsKey(loc))
                    byLoc.put(loc, new ArrayList<Difference>());

            for (Map.Entry<String, List<Difference>> e : byLoc.entrySet()) {
                String loc = e.getKey();
                String title = titles.get(loc);
                sb.append("\n== ").append(title != null ? title : loc).append(" ==\n");
                for (Difference d : e.getValue()) {
                    sb.append("  [").append(d.kind).append("] ");
                    if (d.side != Side.BOTH)
                        sb.append(d.kind == Kind.DUPLICATE_NAME ? "in " : "only in ").append(d.side).append(": ");
                    sb.append(d.message).append('\n');
                }
                EnumMap<Kind, Integer> om = omitted.get(loc);
                if (om != null)
                    for (Map.Entry<Kind, Integer> o : om.entrySet())
                        sb.append("  ... ").append(o.getValue()).append(" more ").append(o.getKey())
                                .append(" difference(s)\n");
            }
            return sb.toString();
        }
    }

    /** Interruption de la comparaison à la première différence (equals). */
    private static final class StopException extends RuntimeException {
        private static final long serialVersionUID = 1L;
        static final StopException INSTANCE = new StopException();

        private StopException() {
            super(null, null, false, false);
        }
    }

    // =====================================================================
    // API
    // =====================================================================

    /**
     * Égalité de deux familles avec les options par défaut.
     *
     * @param a première famille
     * @param b seconde famille
     * @return true si aucune différence
     */
    public static boolean equals(RCAFamily a, RCAFamily b) {
        return equals(a, b, new Options());
    }

    /**
     * Égalité de deux familles ; s'arrête à la première différence.
     *
     * @param a   première famille
     * @param b   seconde famille
     * @param opt options
     * @return true si aucune différence
     */
    public static boolean equals(RCAFamily a, RCAFamily b, Options opt) {
        if (a == b)
            return true;
        if (a == null || b == null)
            return false;
        Report report = new Report(a, b, opt, true);
        try {
            run(a, b, opt, report);
            return true;
        } catch (StopException e) {
            return false;
        }
    }

    /**
     * Rapport de comparaison avec les options par défaut.
     *
     * @param a première famille
     * @param b seconde famille
     * @return le rapport
     */
    public static Report compare(RCAFamily a, RCAFamily b) {
        return compare(a, b, new Options());
    }

    /**
     * Rapport de comparaison.
     *
     * @param a   première famille
     * @param b   seconde famille
     * @param opt options
     * @return le rapport
     */
    public static Report compare(RCAFamily a, RCAFamily b, Options opt) {
        Objects.requireNonNull(a, "family A");
        Objects.requireNonNull(b, "family B");
        Report report = new Report(a, b, opt, false);
        if (a != b)
            run(a, b, opt, report);
        return report;
    }

    /**
     * Égalité de deux contextes binaires avec les options par défaut.
     *
     * @param a premier contexte
     * @param b second contexte
     * @return true si aucune différence
     */
    public static boolean equals(IBinaryContext a, IBinaryContext b) {
        return equals(a, b, new Options());
    }

    /**
     * Égalité de deux contextes binaires (objets, attributs, incidence, par
     * noms) ; s'arrête à la première différence. Les noms des contextes ne
     * sont pas comparés.
     *
     * @param a   premier contexte
     * @param b   second contexte
     * @param opt options ({@link Options#checkFamilyName} est sans effet)
     * @return true si aucune différence
     */
    public static boolean equals(IBinaryContext a, IBinaryContext b, Options opt) {
        if (a == b)
            return true;
        if (a == null || b == null)
            return false;
        Report report = new Report(a, b, opt, true);
        try {
            compareContexts(a, b, null, null, "attribute", LOC_CTX + a.getName(), opt, report);
            return true;
        } catch (StopException e) {
            return false;
        }
    }

    /**
     * Rapport de comparaison de deux contextes binaires avec les options par
     * défaut.
     *
     * @param a premier contexte
     * @param b second contexte
     * @return le rapport
     */
    public static Report compare(IBinaryContext a, IBinaryContext b) {
        return compare(a, b, new Options());
    }

    /**
     * Rapport de comparaison de deux contextes binaires (objets, attributs,
     * incidence, par noms). Les noms des contextes ne sont pas comparés.
     *
     * @param a   premier contexte
     * @param b   second contexte
     * @param opt options ({@link Options#checkFamilyName} est sans effet)
     * @return le rapport
     */
    public static Report compare(IBinaryContext a, IBinaryContext b, Options opt) {
        Objects.requireNonNull(a, "context A");
        Objects.requireNonNull(b, "context B");
        Report report = new Report(a, b, opt, false);
        if (a != b) {
            String loc = LOC_CTX + a.getName();
            report.title(loc, "context " + q(a.getName()) + " / " + q(b.getName()) + " (A: " + dim(a) + ", B: "
                    + dim(b) + ")");
            compareContexts(a, b, null, null, "attribute", loc, opt, report);
        }
        return report;
    }

    // =====================================================================
    // Recherche d'un contexte dans une famille
    // =====================================================================

    /**
     * Proximité entre un contexte de la famille et le contexte recherché.
     * Les trois similarités sont des indices de Jaccard calculés sur les noms :
     * ensembles d'objets, ensembles d'attributs, et ensembles de croix
     * (nom d'objet, nom d'attribut). Deux ensembles vides ont une similarité
     * de 1.
     */
    public static final class ContextMatch {
        private final FRContext context;
        private final boolean relational;
        private final double objectSimilarity;
        private final double attributeSimilarity;
        private final double incidenceSimilarity;
        private final boolean identical;
        private final boolean nameMatch;

        ContextMatch(FRContext context, boolean relational, double[] sim, boolean identical, boolean nameMatch) {
            this.context = context;
            this.relational = relational;
            this.objectSimilarity = sim[0];
            this.attributeSimilarity = sim[1];
            this.incidenceSimilarity = sim[2];
            this.identical = identical;
            this.nameMatch = nameMatch;
        }

        /** @return le contexte de la famille */
        public FRContext getContext() {
            return context;
        }

        /** @return true pour un contexte relationnel, false pour un contexte formel */
        public boolean isRelational() {
            return relational;
        }

        /** @return {@link #LOC_RC} ou {@link #LOC_FC} suivi du nom du contexte */
        public String getLocation() {
            return (relational ? LOC_RC : LOC_FC) + context.getName();
        }

        public double getObjectSimilarity() {
            return objectSimilarity;
        }

        public double getAttributeSimilarity() {
            return attributeSimilarity;
        }

        public double getIncidenceSimilarity() {
            return incidenceSimilarity;
        }

        /** @return moyenne des trois similarités, dans [0,1] */
        public double getScore() {
            return (objectSimilarity + attributeSimilarity + incidenceSimilarity) / 3;
        }

        /** @return true si le contexte est identique au contexte recherché (selon les options) */
        public boolean isIdentical() {
            return identical;
        }

        /** @return true si le nom du contexte (ou de sa relation) est celui du contexte recherché */
        public boolean isNameMatch() {
            return nameMatch;
        }

        @Override
        public String toString() {
            return String.format(java.util.Locale.ROOT, "%s score=%.3f (objects=%.3f attributes=%.3f incidence=%.3f)%s%s",
                    getLocation(), getScore(), objectSimilarity, attributeSimilarity, incidenceSimilarity,
                    identical ? " IDENTICAL" : "", nameMatch ? " [same name]" : "");
        }
    }

    /**
     * Recherche un contexte dans une famille : chaque contexte formel et
     * relationnel de la famille est comparé au contexte donné.
     *
     * <p>Le résultat est trié : contextes identiques d'abord, puis score
     * décroissant, puis contextes de même nom. Le nom du contexte recherché
     * ({@link IBinaryContext#getName()}) sert seulement à départager.
     *
     * @param family la famille
     * @param ctx    le contexte recherché
     * @param opt    options (utilisées pour le test d'identité)
     * @return tous les contextes de la famille, du plus proche au plus éloigné
     */
    public static List<ContextMatch> findContext(RCAFamily family, IBinaryContext ctx, Options opt) {
        Objects.requireNonNull(family, "family");
        Objects.requireNonNull(ctx, "context");
        List<ContextMatch> matches = new ArrayList<>();
        String name = ctx.getName();
        for (FormalContext fc : family.getFormalContexts())
            matches.add(match(fc, false, ctx, opt, Objects.equals(fc.getName(), name)));
        for (RelationalContext rc : family.getRelationalContexts())
            matches.add(match(rc, true, ctx, opt,
                    Objects.equals(rc.getName(), name) || Objects.equals(rc.getRelationName(), name)));
        Collections.sort(matches, (m1, m2) -> {
            if (m1.identical != m2.identical)
                return m1.identical ? -1 : 1;
            int c = Double.compare(m2.getScore(), m1.getScore());
            if (c != 0)
                return c;
            if (m1.nameMatch != m2.nameMatch)
                return m1.nameMatch ? -1 : 1;
            return 0;
        });
        return matches;
    }

    private static ContextMatch match(FRContext frc, boolean relational, IBinaryContext ctx, Options opt,
            boolean nameMatch) {
        double[] sim = similarity(frc.getContext(), ctx);
        boolean identical = sim[0] == 1 && sim[1] == 1 && sim[2] == 1 && equals(frc.getContext(), ctx, opt);
        return new ContextMatch(frc, relational, sim, identical, nameMatch);
    }

    /** Similarités de Jaccard {objets, attributs, incidence}, appariement par noms. */
    private static double[] similarity(IBinaryContext ca, IBinaryContext cb) {
        Map<String, Integer> objA = firstIndex(ca, true), objB = firstIndex(cb, true);
        Map<String, Integer> attA = firstIndex(ca, false), attB = firstIndex(cb, false);
        int[] objAB = map(objA, objB, ca.getObjectCount());
        int[] attAB = map(attA, attB, ca.getAttributeCount());
        int commonObj = 0, commonAtt = 0;
        for (int i : objAB)
            if (i >= 0)
                commonObj++;
        for (int i : attAB)
            if (i >= 0)
                commonAtt++;
        // croix comptées sur les objets et attributs non dupliqués
        long incA = crosses(ca, objA, attA), incB = crosses(cb, objB, attB), incCommon = 0;
        for (Map.Entry<String, Integer> e : attA.entrySet()) {
            int i = e.getValue(), j = attAB[i];
            if (j < 0)
                continue;
            ISet extB = cb.getExtent(j);
            for (Iterator<Integer> it = ca.getExtent(i).iterator(); it.hasNext();) {
                int oA = it.next();
                int oB = objAB[oA];
                if (oB >= 0 && extB.contains(oB))
                    incCommon++;
            }
        }
        return new double[] { jaccard(commonObj, objA.size(), objB.size()),
                jaccard(commonAtt, attA.size(), attB.size()), jaccard(incCommon, incA, incB) };
    }

    private static Map<String, Integer> firstIndex(IBinaryContext c, boolean objects) {
        Map<String, Integer> m = new HashMap<>();
        int n = objects ? c.getObjectCount() : c.getAttributeCount();
        for (int i = 0; i < n; i++) {
            String name = objects ? c.getObjectName(i) : c.getAttributeName(i);
            if (!m.containsKey(name))
                m.put(name, i);
        }
        return m;
    }

    private static long crosses(IBinaryContext c, Map<String, Integer> objs, Map<String, Integer> atts) {
        boolean[] keptObj = new boolean[c.getObjectCount()];
        for (int i : objs.values())
            keptObj[i] = true;
        long n = 0;
        for (int a : atts.values())
            for (Iterator<Integer> it = c.getExtent(a).iterator(); it.hasNext();)
                if (keptObj[it.next()])
                    n++;
        return n;
    }

    private static double jaccard(long common, long sizeA, long sizeB) {
        long union = sizeA + sizeB - common;
        return union == 0 ? 1.0 : (double) common / union;
    }

    // =====================================================================
    // Comparaison
    // =====================================================================

    private static void run(RCAFamily a, RCAFamily b, Options opt, Report r) {
        r.title(LOC_FAMILY, "family");
        r.title(LOC_STRUCTURE, "structure (contexts, relations, operators)");

        if (opt.isCheckFamilyName() && !Objects.equals(a.getName(), b.getName()))
            r.add(Kind.FAMILY_NAME, Side.BOTH, LOC_FAMILY, "A=" + q(a.getName()) + ", B=" + q(b.getName()));

        // --- contextes formels (sommets)
        Map<String, FormalContext> fa = indexFormal(a.getFormalContexts());
        Map<String, FormalContext> fb = indexFormal(b.getFormalContexts());
        for (String name : fa.keySet())
            if (!fb.containsKey(name))
                r.add(Kind.FORMAL_CONTEXT, Side.A, LOC_STRUCTURE, "formal context " + q(name));
        for (String name : fb.keySet())
            if (!fa.containsKey(name))
                r.add(Kind.FORMAL_CONTEXT, Side.B, LOC_STRUCTURE, "formal context " + q(name));
        if (opt.isCheckOrder())
            compareOrder(new ArrayList<>(fa.keySet()), new ArrayList<>(fb.keySet()), "formal context",
                    LOC_STRUCTURE, r);

        // --- contextes relationnels (arcs) et opérateurs
        List<RelationalContext[]> pairs = matchRelations(a, b, opt, r);

        // --- contenu des contextes formels communs
        for (Map.Entry<String, FormalContext> e : fa.entrySet()) {
            FormalContext fcB = fb.get(e.getKey());
            if (fcB == null)
                continue;
            FormalContext fcA = e.getValue();
            String loc = LOC_FC + e.getKey();
            r.title(loc, "formal context " + q(e.getKey()) + " (A: " + dim(fcA.getContext()) + ", B: "
                    + dim(fcB.getContext()) + ")");
            compareContexts(fcA.getContext(), fcB.getContext(), fcA, fcB, "attribute", loc, opt, r);
        }

        // --- contenu des contextes relationnels appariés
        for (RelationalContext[] p : pairs) {
            String loc = LOC_RC + p[0].getName();
            String title = "relational context " + q(p[0].getName());
            if (!p[0].getName().equals(p[1].getName()))
                title += " / B: " + q(p[1].getName());
            r.title(loc, title + " (A: " + dim(p[0].getContext()) + ", B: " + dim(p[1].getContext()) + ")");
            compareContexts(p[0].getContext(), p[1].getContext(), null, null, "target object", loc, opt, r);
        }
    }

    /**
     * Apparie les contextes relationnels par nom de relation puis par
     * opérateur, signale les relations absentes, les changements d'opérateur
     * et de source/cible. Retourne les paires à comparer en contenu.
     */
    private static List<RelationalContext[]> matchRelations(RCAFamily a, RCAFamily b, Options opt, Report r) {
        Map<String, List<RelationalContext>> ra = groupByRelation(a.getRelationalContexts());
        Map<String, List<RelationalContext>> rb = groupByRelation(b.getRelationalContexts());
        List<RelationalContext[]> pairs = new ArrayList<>();

        for (Map.Entry<String, List<RelationalContext>> e : ra.entrySet()) {
            String rel = e.getKey();
            List<RelationalContext> lb0 = rb.get(rel);
            if (lb0 == null) {
                for (RelationalContext rc : e.getValue())
                    r.add(Kind.RELATIONAL_CONTEXT, Side.A, LOC_STRUCTURE, "relation " + describe(a, rc));
                continue;
            }
            List<RelationalContext> la = new ArrayList<>(e.getValue());
            List<RelationalContext> lb = new ArrayList<>(lb0);
            // appariement par opérateur (normalisé)
            for (Iterator<RelationalContext> itA = la.iterator(); itA.hasNext();) {
                RelationalContext rcA = itA.next();
                String opA = normalizeOperator(operatorOf(rcA));
                for (Iterator<RelationalContext> itB = lb.iterator(); itB.hasNext();) {
                    RelationalContext rcB = itB.next();
                    if (opA.equals(normalizeOperator(operatorOf(rcB)))) {
                        pairs.add(new RelationalContext[] { rcA, rcB });
                        itA.remove();
                        itB.remove();
                        break;
                    }
                }
            }
            if (la.size() == 1 && lb.size() == 1) {
                // un seul contexte restant de chaque côté : changement d'opérateur
                RelationalContext rcA = la.get(0), rcB = lb.get(0);
                r.add(Kind.OPERATOR, Side.BOTH, LOC_STRUCTURE, "relation " + q(rel) + ": A=" + operatorOf(rcA)
                        + ", B=" + operatorOf(rcB));
                pairs.add(new RelationalContext[] { rcA, rcB });
            } else {
                for (RelationalContext rc : la)
                    r.add(Kind.RELATIONAL_CONTEXT, Side.A, LOC_STRUCTURE, "relation " + describe(a, rc));
                for (RelationalContext rc : lb)
                    r.add(Kind.RELATIONAL_CONTEXT, Side.B, LOC_STRUCTURE, "relation " + describe(b, rc));
            }
        }
        for (Map.Entry<String, List<RelationalContext>> e : rb.entrySet())
            if (!ra.containsKey(e.getKey()))
                for (RelationalContext rc : e.getValue())
                    r.add(Kind.RELATIONAL_CONTEXT, Side.B, LOC_STRUCTURE, "relation " + describe(b, rc));

        // source et cible des paires
        for (RelationalContext[] p : pairs) {
            String srcA = nameOf(a.getSourceOf(p[0])), srcB = nameOf(b.getSourceOf(p[1]));
            String tgtA = nameOf(a.getTargetOf(p[0])), tgtB = nameOf(b.getTargetOf(p[1]));
            if (!Objects.equals(srcA, srcB))
                r.add(Kind.SOURCE, Side.BOTH, LOC_STRUCTURE,
                        "relation " + q(p[0].getName()) + ": source A=" + q(srcA) + ", B=" + q(srcB));
            if (!Objects.equals(tgtA, tgtB))
                r.add(Kind.TARGET, Side.BOTH, LOC_STRUCTURE,
                        "relation " + q(p[0].getName()) + ": target A=" + q(tgtA) + ", B=" + q(tgtB));
        }

        if (opt.isCheckOrder()) {
            List<String> na = new ArrayList<>(), nb = new ArrayList<>();
            for (RelationalContext rc : a.getRelationalContexts())
                na.add(rc.getName());
            for (RelationalContext rc : b.getRelationalContexts())
                nb.add(rc.getName());
            compareOrder(na, nb, "relational context", LOC_STRUCTURE, r);
        }
        return pairs;
    }

    /**
     * Compare deux contextes binaires par noms d'objets et d'attributs.
     *
     * @param fcA,fcB  contextes formels englobants (null pour un contexte
     *                 relationnel) : permettent de qualifier les attributs
     *                 natifs / relationnels
     * @param attrTerm terme désignant les colonnes dans le rapport
     */
    private static void compareContexts(IBinaryContext ca, IBinaryContext cb, FormalContext fcA,
            FormalContext fcB, String attrTerm, String loc, Options opt, Report r) {
        // --- objets
        int nObjA = ca.getObjectCount(), nObjB = cb.getObjectCount();
        String[] objNamesA = new String[nObjA], objNamesB = new String[nObjB];
        for (int i = 0; i < nObjA; i++)
            objNamesA[i] = ca.getObjectName(i);
        for (int i = 0; i < nObjB; i++)
            objNamesB[i] = cb.getObjectName(i);
        Map<String, Integer> objA = indexNames(objNamesA, "object", Side.A, loc, r);
        Map<String, Integer> objB = indexNames(objNamesB, "object", Side.B, loc, r);
        int[] objAB = map(objA, objB, nObjA);
        int[] objBA = map(objB, objA, nObjB);
        for (Map.Entry<String, Integer> e : objA.entrySet())
            if (objAB[e.getValue()] < 0)
                r.add(Kind.OBJECT, Side.A, loc, "object " + q(e.getKey()));
        for (Map.Entry<String, Integer> e : objB.entrySet())
            if (objBA[e.getValue()] < 0)
                r.add(Kind.OBJECT, Side.B, loc, "object " + q(e.getKey()));

        // --- attributs
        int nAttA = ca.getAttributeCount(), nAttB = cb.getAttributeCount();
        String[] attNamesA = new String[nAttA], attNamesB = new String[nAttB];
        for (int i = 0; i < nAttA; i++)
            attNamesA[i] = ca.getAttributeName(i);
        for (int i = 0; i < nAttB; i++)
            attNamesB[i] = cb.getAttributeName(i);
        Map<String, Integer> attA = indexNames(attNamesA, attrTerm, Side.A, loc, r);
        Map<String, Integer> attB = indexNames(attNamesB, attrTerm, Side.B, loc, r);
        int[] attAB = map(attA, attB, nAttA);
        int[] attBA = map(attB, attA, nAttB);
        for (Map.Entry<String, Integer> e : attA.entrySet())
            if (attAB[e.getValue()] < 0)
                r.add(Kind.ATTRIBUTE, Side.A, loc, attrTerm + " " + q(e.getKey()) + kindSuffix(fcA, e.getValue()));
        for (Map.Entry<String, Integer> e : attB.entrySet())
            if (attBA[e.getValue()] < 0)
                r.add(Kind.ATTRIBUTE, Side.B, loc, attrTerm + " " + q(e.getKey()) + kindSuffix(fcB, e.getValue()));

        // --- nature natif / relationnel des attributs communs
        if (fcA != null && fcB != null) {
            for (int i = 0; i < nAttA; i++) {
                int j = attAB[i];
                if (j < 0)
                    continue;
                boolean relA = fcA.isRelationalAttribute(i), relB = fcB.isRelationalAttribute(j);
                if (relA != relB)
                    r.add(Kind.ATTRIBUTE_KIND, Side.BOTH, loc, attrTerm + " " + q(attNamesA[i]) + ": A="
                            + (relA ? "relational" : "native") + ", B=" + (relB ? "relational" : "native"));
            }
        }

        // --- incidence sur objets x attributs communs (parcours des extensions)
        for (int i = 0; i < nAttA; i++) {
            int j = attAB[i];
            if (j < 0)
                continue;
            ISet extA = ca.getExtent(i), extB = cb.getExtent(j);
            for (Iterator<Integer> it = extA.iterator(); it.hasNext();) {
                int oA = it.next();
                int oB = oA < objAB.length ? objAB[oA] : -1;
                if (oB >= 0 && !extB.contains(oB))
                    r.add(Kind.INCIDENCE, Side.A, loc, "(" + q(objNamesA[oA]) + ", " + q(attNamesA[i]) + ")");
            }
            for (Iterator<Integer> it = extB.iterator(); it.hasNext();) {
                int oB = it.next();
                int oA = oB < objBA.length ? objBA[oB] : -1;
                if (oA >= 0 && !extA.contains(oA))
                    r.add(Kind.INCIDENCE, Side.B, loc, "(" + q(objNamesB[oB]) + ", " + q(attNamesB[j]) + ")");
            }
        }

        // --- ordre
        if (opt.isCheckOrder()) {
            compareOrder(Arrays.asList(objNamesA), Arrays.asList(objNamesB), "object", loc, r);
            compareOrder(Arrays.asList(attNamesA), Arrays.asList(attNamesB), attrTerm, loc, r);
        }
    }

    /**
     * Signale les éléments communs dont la position relative diffère : on
     * compare les deux séquences restreintes aux éléments communs.
     */
    private static void compareOrder(List<String> a, List<String> b, String term, String loc, Report r) {
        HashSet<String> inA = new HashSet<>(a), inB = new HashSet<>(b);
        List<String> ca = new ArrayList<>(), cb = new ArrayList<>();
        for (String s : a)
            if (inB.contains(s))
                ca.add(s);
        for (String s : b)
            if (inA.contains(s))
                cb.add(s);
        int n = Math.min(ca.size(), cb.size());
        for (int k = 0; k < n; k++)
            if (!Objects.equals(ca.get(k), cb.get(k)))
                r.add(Kind.ORDER, Side.BOTH, loc, term + " at common rank " + k + ": A=" + q(ca.get(k)) + ", B="
                        + q(cb.get(k)));
    }

    // =====================================================================
    // Utilitaires
    // =====================================================================

    private static Map<String, FormalContext> indexFormal(Collection<FormalContext> fcs) {
        Map<String, FormalContext> m = new LinkedHashMap<>();
        for (FormalContext fc : fcs)
            m.put(fc.getName(), fc);
        return m;
    }

    private static Map<String, List<RelationalContext>> groupByRelation(Collection<RelationalContext> rcs) {
        Map<String, List<RelationalContext>> m = new LinkedHashMap<>();
        for (RelationalContext rc : rcs) {
            List<RelationalContext> l = m.get(rc.getRelationName());
            if (l == null) {
                l = new ArrayList<>();
                m.put(rc.getRelationName(), l);
            }
            l.add(rc);
        }
        return m;
    }

    /** Nom -> indice de première occurrence ; signale les doublons. */
    private static Map<String, Integer> indexNames(String[] names, String term, Side side, String loc, Report r) {
        Map<String, Integer> m = new LinkedHashMap<>();
        for (int i = 0; i < names.length; i++) {
            Integer prev = m.get(names[i]);
            if (prev == null)
                m.put(names[i], i);
            else
                r.add(Kind.DUPLICATE_NAME, side, loc,
                        term + " " + q(names[i]) + " at indices " + prev + " and " + i);
        }
        return m;
    }

    /** Tableau indice source -> indice cible (-1 si absent ou doublon). */
    private static int[] map(Map<String, Integer> from, Map<String, Integer> to, int size) {
        int[] t = new int[size];
        Arrays.fill(t, -1);
        for (Map.Entry<String, Integer> e : from.entrySet()) {
            Integer j = to.get(e.getKey());
            if (j != null)
                t[e.getValue()] = j;
        }
        return t;
    }

    /**
     * Opérateur brut d'un contexte relationnel, déduit de son nom
     * (operator + "_" + relationName), le champ n'étant pas exposé.
     */
    private static String operatorOf(RelationalContext rc) {
        String name = rc.getName(), rel = rc.getRelationName();
        int len = name.length() - rel.length() - 1;
        return len >= 0 && name.endsWith("_" + rel) ? name.substring(0, len) : name;
    }

    /** Normalise le paramètre des opérateurs paramétrés (existForallN50 == existForallN50.0). */
    private static String normalizeOperator(String op) {
        if (!MyScalingOperatorFactory.hasParameter(op))
            return op;
        String base = op.startsWith("existForallN") ? "existForallN" : "existContainsN";
        try {
            return base + MyScalingOperatorFactory.getParameter(op);
        } catch (NumberFormatException e) {
            return op;
        }
    }

    private static String describe(RCAFamily f, RelationalContext rc) {
        return q(rc.getRelationName()) + " [" + operatorOf(rc) + "] " + nameOf(f.getSourceOf(rc)) + " -> "
                + nameOf(f.getTargetOf(rc));
    }

    private static String nameOf(FormalContext fc) {
        return fc == null ? null : fc.getName();
    }

    private static String kindSuffix(FormalContext fc, int attr) {
        return fc != null && fc.isRelationalAttribute(attr) ? " (relational)" : "";
    }

    private static String dim(IBinaryContext c) {
        return c.getObjectCount() + "x" + c.getAttributeCount();
    }

    private static String q(String s) {
        return s == null ? "null" : "\"" + s + "\"";
    }
}
