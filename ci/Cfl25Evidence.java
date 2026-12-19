// CFL-25 — Verificateur de preuves de contrat (outil CI autonome, Java 21).
//
// Petit outil mono-fichier, SANS dependance externe ni composant de production. Lecture de POM
// effectifs (namespace-aware), de rapports Surefire (niveau testcase), de JAR de stubs et de logs
// de resolution Aether. Lance via le source-launcher :  java ci/Cfl25Evidence.java <cmd> [options]
//
// Ce fichier DOIT rester identique entre cartati-issuer / cartati-switch / cartati-acquirer
// (empreinte comparee). Duplication limitee assumee : evite une bibliotheque Jenkins partagee.
//
// Sous-commandes (0 = PASS, !=0 = FAIL) :
//   preflight   --effective-pom <f> --role <C|B|A>
//   surefire    --dir <d> [--dir <d>] --expect <FQN>:<min> [--expect ...]
//                        [--require-case <FQN>#<methode> ...]
//   xmlprops    --xml <f> --require-prop-eq <nom>=<cheminAbsolu> [--require-prop-eq ...]
//   resolution  --log <f> --artifact <artifactId> --classifier <c> --version <v>
//                        --expect-jar <cheminAbsolu> [--check-exists]
//   stubs       --jar <f> --gav <g:a:v[:classifier]> --min-mappings <n>
//                        [--contracts-dir <d>] [--no-scenario]
//   stubcompare --produced <f> --installed <f> [--archive <f>]
//   sha256      <fichier>

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.regex.*;
import java.util.stream.Collectors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.*;

public final class Cfl25Evidence {

    static final List<String> errors = new ArrayList<>();
    static void fail(String m) { errors.add(m); System.out.println("  [FAIL] " + m); }
    static void ok(String m)   { System.out.println("  [ok]   " + m); }

    public static void main(String[] args) throws Exception {
        if (args.length == 0) { System.err.println("sous-commande requise"); System.exit(2); }
        String cmd = args[0];
        Map<String,List<String>> o = parseOpts(Arrays.copyOfRange(args, 1, args.length));
        System.out.println("== Cfl25Evidence " + cmd + " ==");
        switch (cmd) {
            case "preflight"   -> preflight(o);
            case "surefire"    -> surefire(o);
            case "xmlprops"    -> xmlprops(o);
            case "resolution"  -> resolution(o);
            case "stubs"       -> stubs(o);
            case "stubcompare" -> stubcompare(o);
            case "sha256"      -> { System.out.println(sha256(Path.of(args[1])) + "  " + args[1]); return; }
            default -> { System.err.println("sous-commande inconnue: " + cmd); System.exit(2); }
        }
        if (errors.isEmpty()) System.out.println("RESULT " + cmd + ": PASS");
        else { System.out.println("RESULT " + cmd + ": FAIL (" + errors.size() + ")"); System.exit(1); }
    }

    // ===================== preflight : build ACTIF, namespace-aware ==========================
    static void preflight(Map<String,List<String>> o) throws Exception {
        String role = one(o, "role");
        if (!role.equals("C") && !role.equals("B") && !role.equals("A")) { fail("role invalide: " + role); return; }
        Element project = parse(Path.of(one(o, "effective-pom"))).getDocumentElement();
        // Build ACTIF (project/build), hors project/profiles (non descendu) et hors build/pluginManagement.
        Element build = child(project, "build");
        Element plugins = build == null ? null : child(build, "plugins");
        List<Element> pluginList = plugins == null ? List.of() : children(plugins, "plugin");
        Element deps = child(project, "dependencies");
        List<Element> depList = deps == null ? List.of() : children(deps, "dependency");

        boolean provider = role.equals("C") || role.equals("B");
        boolean consumer = role.equals("A") || role.equals("B");

        if (provider) {
            Element scc = pluginByArtifact(pluginList, "spring-cloud-contract-maven-plugin");
            if (scc == null) fail("plugin generateur SCC absent du build actif (fournisseur)");
            else {
                Element cfg = child(scc, "configuration");
                if (cfg != null && "true".equals(textOf(child(cfg, "failOnNoContracts")))) ok("SCC + failOnNoContracts=true (fournisseur)");
                else fail("failOnNoContracts=true absent de la configuration SCC (fournisseur)");
            }
            requireSurefireExecution(pluginList, "ContractVerifierTest", "execution fournisseur (*ContractVerifierTest, failIfNoTests=true)");
        }
        if (consumer) {
            Element bh = pluginByArtifact(pluginList, "build-helper-maven-plugin");
            if (bh != null && pluginMentionsSource(bh, "contract-tests/java")) ok("build-helper add-test-source ../contract-tests/java (consommateur)");
            else fail("source de test additionnelle ../contract-tests/java absente du build actif (consommateur)");
            if (depByArtifact(depList, "spring-cloud-starter-contract-stub-runner") != null) ok("dependance active Stub Runner (consommateur)");
            else fail("dependance de test spring-cloud-starter-contract-stub-runner absente du build actif (consommateur)");
            requireSurefireExecution(pluginList, "ConsumerContractTest", "execution consommateur (*ConsumerContractTest, failIfNoTests=true)");
        }
    }

    // Exige une execution Surefire REELLEMENT EXECUTABLE : <include> contenant `needle`,
    // failIfNoTests=true, goal `test` lie et phase compatible (ni absente, ni "none").
    static void requireSurefireExecution(List<Element> pluginList, String needle, String label) {
        Element sf = pluginByArtifact(pluginList, "maven-surefire-plugin");
        if (sf == null) { fail("maven-surefire-plugin absent du build actif -> " + label); return; }
        Element execs = child(sf, "executions");
        if (execs == null) { fail("aucune <executions> surefire -> " + label); return; }
        String why = "";
        for (Element ex : children(execs, "execution")) {
            Element cfg = child(ex, "configuration");
            Element includes = cfg == null ? null : child(cfg, "includes");
            boolean inc = includes != null && children(includes, "include").stream().anyMatch(i -> textOf(i).contains(needle));
            if (!inc) continue; // on ne considere que l'execution qui CIBLE ces tests
            String id = textOf(child(ex, "id"));
            boolean fin = "true".equals(textOf(child(cfg, "failIfNoTests")));
            Element goals = child(ex, "goals");
            boolean goalTest = goals != null && children(goals, "goal").stream().anyMatch(g -> "test".equals(textOf(g)));
            String phase = textOf(child(ex, "phase"));
            boolean phaseOk = phase != null && !phase.isEmpty() && !"none".equalsIgnoreCase(phase);
            if (fin && goalTest && phaseOk) { ok(label + " [id=" + id + ", phase=" + phase + ", goal=test, failIfNoTests=true]"); return; }
            why = "[id=" + id + "] failIfNoTests=" + fin + " goalTest=" + goalTest + " phase=" + (phase == null ? "<absente>" : phase);
        }
        fail(label + " INTROUVABLE/non executable (" + (why.isEmpty() ? "aucun <include> ne cible ces tests" : why)
                + ") ; requis : include + failIfNoTests=true + goal test + phase != none");
    }

    // ===================== surefire : niveau testcase, FQN, methodes requises ================
    static void surefire(Map<String,List<String>> o) throws Exception {
        Map<String,int[]> agg = new LinkedHashMap<>();        // FQN -> {tests,fail,err,skip,caseCount}
        Map<String,Set<String>> methods = new LinkedHashMap<>(); // FQN -> noms de testcase
        for (String d : o.getOrDefault("dir", List.of())) {
            Path dir = Path.of(d);
            if (!Files.isDirectory(dir)) { fail("repertoire surefire absent: " + dir); continue; }
            try (var s = Files.list(dir)) {
                for (Path f : s.filter(x -> x.getFileName().toString().matches("TEST-.*\\.xml")).collect(Collectors.toList())) {
                    Element ts = parse(f).getDocumentElement();
                    String fqn = ts.getAttribute("name");
                    int tests = iattr(ts, "tests"), fails = iattr(ts, "failures"), errs = iattr(ts, "errors"), skip = iattr(ts, "skipped");
                    List<Element> cases = children(ts, "testcase");
                    int cc = cases.size();
                    int childFail = 0, childSkip = 0;
                    Set<String> ms = methods.computeIfAbsent(fqn, k -> new LinkedHashSet<>());
                    for (Element c : cases) {
                        ms.add(c.getAttribute("name"));
                        if (!children(c, "failure").isEmpty() || !children(c, "error").isEmpty()) childFail++;
                        if (!children(c, "skipped").isEmpty()) childSkip++;
                    }
                    // coherence attribut <-> elements
                    if (cc != tests) fail(fqn + " : attribut tests=" + tests + " != " + cc + " element(s) <testcase>");
                    if (tests > 0 && cc == 0) fail(fqn + " : tests=" + tests + " mais zero <testcase>");
                    if (childFail != fails + errs) fail(fqn + " : <failure>/<error> (" + childFail + ") != attributs failures+errors (" + (fails+errs) + ")");
                    if (childSkip != skip) fail(fqn + " : <skipped> (" + childSkip + ") != attribut skipped (" + skip + ")");
                    agg.merge(fqn, new int[]{tests,fails,errs,skip,cc}, (a,b) -> new int[]{a[0]+b[0],a[1]+b[1],a[2]+b[2],a[3]+b[3],a[4]+b[4]});
                }
            }
        }
        for (String spec : o.getOrDefault("expect", List.of())) {
            int i = spec.lastIndexOf(':');
            String fqn = spec.substring(0, i); int min = Integer.parseInt(spec.substring(i + 1));
            int[] v = agg.get(fqn);
            if (v == null) { fail("suite attendue absente (FQN exact): " + fqn); continue; }
            if (v[1] != 0 || v[2] != 0) { fail(fqn + " : echecs=" + v[1] + " erreurs=" + v[2]); continue; }
            if (v[3] != 0) { fail(fqn + " : " + v[3] + " test(s) ignore(s)"); continue; }
            if (v[4] < min) { fail(fqn + " : " + v[4] + " testcase < attendu " + min); continue; }
            ok(fqn + " : testcase=" + v[4] + " (>=" + min + "), coherent, 0 echec/erreur/ignore");
        }
        for (String rc : o.getOrDefault("require-case", List.of())) {
            int h = rc.indexOf('#');
            String fqn = rc.substring(0, h), m = rc.substring(h + 1);
            Set<String> ms = methods.get(fqn);
            if (ms != null && ms.contains(m)) ok("cas requis present : " + fqn + "#" + m);
            else fail("cas requis ABSENT : " + fqn + "#" + m + " (un cas nouveau ne compense pas un cas requis disparu)");
        }
    }

    // ===================== xmlprops : egalite de chemins absolus normalises ==================
    static void xmlprops(Map<String,List<String>> o) throws Exception {
        Element ts = parse(Path.of(one(o, "xml"))).getDocumentElement();
        Map<String,String> props = new HashMap<>();
        for (Element e : descendants(ts, "property")) props.put(e.getAttribute("name"), e.getAttribute("value"));
        for (String req : o.getOrDefault("require-prop-eq", List.of())) {
            int eq = req.indexOf('=');
            String n = req.substring(0, eq), expected = req.substring(eq + 1);
            String val = props.get(n);
            if (val == null || val.isBlank()) { fail("propriete JVM de test absente/vide: " + n); continue; }
            if (norm(val).equals(norm(expected))) ok(n + " == depot du run (" + val + ")");
            else fail(n + " = '" + val + "' != depot du run attendu '" + expected + "' (egalite de chemin normalise)");
        }
    }

    // ===================== resolution Aether : chemin EXACT du JAR resolu ====================
    static void resolution(Map<String,List<String>> o) throws IOException {
        String log = Files.readString(Path.of(one(o, "log")), StandardCharsets.UTF_8);
        String group = one(o, "group"), artifact = one(o, "artifact"), type = one(o, "type"),
               classifier = one(o, "classifier"), version = one(o, "version");
        String expectJar = one(o, "expect-jar");
        boolean checkExists = o.containsKey("check-exists");
        // Ligne stricte : emetteur AetherStubDownloader + GAV complet
        //   "...AetherStubDownloader : Resolved artifact [group:artifact:type:classifier:version] to CHEMIN"
        Matcher m = Pattern.compile("AetherStubDownloader[^\\n]*Resolved artifact \\[([^\\]]+)\\] to ([^\\s]+)").matcher(log);
        String resolvedPath = null; String seenGav = null;
        while (m.find()) {
            String gav = m.group(1);               // group:artifact:type:classifier:version
            String[] p = gav.split(":");
            boolean match = p.length == 5 && p[0].equals(group) && p[1].equals(artifact)
                    && p[2].equals(type) && p[3].equals(classifier) && p[4].equals(version);
            if (match) { resolvedPath = m.group(2); seenGav = gav; break; }
            seenGav = seenGav == null ? gav : seenGav;
        }
        if (resolvedPath == null) { fail("aucune resolution Aether (logger AetherStubDownloader) du GAV complet ["
                + group + ":" + artifact + ":" + type + ":" + classifier + ":" + version + "] (vu: " + seenGav + ")"); return; }
        if (norm(resolvedPath).equals(norm(expectJar))) ok("resolution Aether vers le JAR exact du run : " + resolvedPath);
        else { fail("resolution Aether vers '" + resolvedPath + "' != JAR attendu '" + expectJar + "'"); return; }
        if (checkExists) {
            if (Files.isRegularFile(Path.of(resolvedPath))) ok("JAR resolu present sur disque");
            else fail("JAR resolu absent sur disque: " + resolvedPath);
        }
    }

    // ===================== stubs : mappings vs contrats, scenarios, vide =====================
    static void stubs(Map<String,List<String>> o) throws Exception {
        Path jar = Path.of(one(o, "jar"));
        String gav = one(o, "gav");
        int min = Integer.parseInt(one(o, "min-mappings"));
        boolean noScenario = o.containsKey("no-scenario");
        if (!Files.isRegularFile(jar)) { fail("JAR de stubs absent: " + jar); return; }
        System.out.println("  GAV      : " + gav);
        System.out.println("  JAR      : " + jar);
        System.out.println("  SHA-256  : " + sha256(jar));
        int mappings = 0, scenarioHits = 0, emptyFiles = 0;
        try (ZipFile zf = new ZipFile(jar.toFile())) {
            var en = zf.entries();
            while (en.hasMoreElements()) {
                ZipEntry e = en.nextElement();
                if (e.isDirectory()) continue;
                String n = e.getName();
                if (n.contains("/mappings/") && n.endsWith(".json")) {
                    mappings++;
                    String body = new String(zf.getInputStream(e).readAllBytes(), StandardCharsets.UTF_8);
                    if (body.isBlank()) emptyFiles++;
                    if (body.contains("scenarioName") || body.contains("requiredScenarioState") || body.contains("newScenarioState")) scenarioHits++;
                }
            }
        }
        System.out.println("  mappings : " + mappings);
        if (o.containsKey("contracts-dir")) {
            int contracts = countContracts(Path.of(one(o, "contracts-dir")));
            System.out.println("  contrats : " + contracts);
            if (mappings < contracts) fail(gav + " : " + mappings + " mappings < " + contracts + " contrats source");
            else ok(gav + " : " + mappings + " mappings >= " + contracts + " contrats source");
        }
        if (mappings < min) fail(gav + " : " + mappings + " mappings < attendu " + min);
        else ok(gav + " : " + mappings + " mappings (>=" + min + ")");
        if (emptyFiles > 0) fail(gav + " : " + emptyFiles + " mapping(s) vide(s)");
        if (noScenario) {
            if (scenarioHits > 0) fail(gav + " : " + scenarioHits + " mapping(s) avec cle de scenario (stubs sequentiels refuses)");
            else ok(gav + " : aucun scenarioName/requiredScenarioState/newScenarioState (stubs independants)");
        }
    }
    static int countContracts(Path dir) throws IOException {
        if (!Files.isDirectory(dir)) return 0;
        try (var s = Files.walk(dir)) {
            return (int) s.filter(Files::isRegularFile)
                    .filter(p -> { String n = p.getFileName().toString(); return n.endsWith(".yml") || n.endsWith(".yaml") || n.endsWith(".groovy"); })
                    .count();
        }
    }

    // ===================== stubcompare : produit == installe (meme run) ======================
    static void stubcompare(Map<String,List<String>> o) throws Exception {
        Path prod = Path.of(one(o, "produced")), inst = Path.of(one(o, "installed"));
        if (!Files.isRegularFile(prod)) { fail("JAR produit (target) absent: " + prod); return; }
        if (!Files.isRegularFile(inst)) { fail("JAR installe (depot du run) absent: " + inst); return; }
        String hp = sha256(prod), hi = sha256(inst);
        System.out.println("  produit   : " + prod + "  " + hp);
        System.out.println("  installe  : " + inst + "  " + hi);
        if (hp.equals(hi)) ok("SHA-256 produit == installe (meme run)");
        else fail("SHA-256 produit != installe (meme run)");
        if (o.containsKey("archive")) {
            Path arch = Path.of(one(o, "archive"));
            if (Files.isRegularFile(arch)) {
                String ha = sha256(arch);
                System.out.println("  archive   : " + arch + "  " + ha);
                if (ha.equals(hi)) ok("SHA-256 archive == installe");
                else fail("SHA-256 archive != installe");
            } else fail("copie d'archive absente: " + arch);
        }
    }

    // ===================== utilitaires XML / chemins =========================================
    static String ln(Node n) { return n.getLocalName() != null ? n.getLocalName() : n.getNodeName(); }
    static Element child(Element p, String local) {
        if (p == null) return null;
        for (Node n = p.getFirstChild(); n != null; n = n.getNextSibling())
            if (n.getNodeType() == Node.ELEMENT_NODE && ln(n).equals(local)) return (Element) n;
        return null;
    }
    static List<Element> children(Element p, String local) {
        List<Element> r = new ArrayList<>();
        if (p == null) return r;
        for (Node n = p.getFirstChild(); n != null; n = n.getNextSibling())
            if (n.getNodeType() == Node.ELEMENT_NODE && ln(n).equals(local)) r.add((Element) n);
        return r;
    }
    static List<Element> descendants(Element p, String local) {
        List<Element> r = new ArrayList<>();
        NodeList nl = p.getElementsByTagName("*");
        for (int i = 0; i < nl.getLength(); i++) { Node n = nl.item(i); if (ln(n).equals(local)) r.add((Element) n); }
        return r;
    }
    static String textOf(Element e) { return e == null ? null : e.getTextContent().trim(); }
    static Element pluginByArtifact(List<Element> plugins, String artifact) {
        for (Element pl : plugins) if (artifact.equals(textOf(child(pl, "artifactId")))) return pl;
        return null;
    }
    static Element depByArtifact(List<Element> deps, String artifact) {
        for (Element d : deps) if (artifact.equals(textOf(child(d, "artifactId")))) return d;
        return null;
    }
    static boolean pluginMentionsSource(Element plugin, String needle) {
        Element execs = child(plugin, "executions");
        if (execs == null) return false;
        for (Element ex : children(execs, "execution")) {
            Element cfg = child(ex, "configuration");
            Element sources = cfg == null ? null : child(cfg, "sources");
            if (sources != null) for (Element s : children(sources, "source")) if (textOf(s) != null && textOf(s).contains(needle)) return true;
        }
        return false;
    }
    static String norm(String p) { return Path.of(p).toAbsolutePath().normalize().toString(); }
    static int iattr(Element e, String a) { String v = e.getAttribute(a); return v.isEmpty() ? 0 : Integer.parseInt(v); }
    static Document parse(Path f) throws Exception {
        DocumentBuilderFactory df = DocumentBuilderFactory.newInstance();
        df.setNamespaceAware(true);
        df.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
        return df.newDocumentBuilder().parse(f.toFile());
    }
    static String sha256(Path f) throws IOException {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] h = md.digest(Files.readAllBytes(f));
            StringBuilder sb = new StringBuilder();
            for (byte b : h) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) { throw new IOException(e); }
    }
    static String one(Map<String,List<String>> o, String k) {
        List<String> v = o.get(k);
        if (v == null || v.isEmpty()) { System.err.println("option requise --" + k); System.exit(2); }
        return v.get(0);
    }
    static Map<String,List<String>> parseOpts(String[] a) {
        Map<String,List<String>> m = new LinkedHashMap<>();
        for (int i = 0; i < a.length; i++) {
            if (a[i].startsWith("--")) {
                String k = a[i].substring(2);
                if (i + 1 < a.length && !a[i+1].startsWith("--")) m.computeIfAbsent(k, x -> new ArrayList<>()).add(a[++i]);
                else m.computeIfAbsent(k, x -> new ArrayList<>());
            }
        }
        return m;
    }
}
