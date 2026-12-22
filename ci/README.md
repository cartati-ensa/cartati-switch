# CFL-25 — Intégration CI des tests de contrat (C → B → A)

Ce dossier `ci/` porte le **lot CI** de CFL-25 : faire tourner toute la chaîne de contrat
**C → B → A** dans les pipelines et faire en sorte qu'**un contrat cassé bloque le merge**.
Outil : Spring Cloud Contract 4.1.4.

> **Statut.** Préparation **locale** et **revue statique** du Jenkinsfile. Cette architecture CI
> est une **proposition**, pas une décision collective déjà acquise. Aucune exécution Jenkins,
> aucun check de PR et aucune protection ne sont prouvés par ce dossier (voir « Ce qui reste à
> valider »).

## Rôle de ce dépôt

- **cartati-switch = rôle B** : à la fois **consommateur B → C** et **fournisseur A → B**. Module :
  `switch-service`. B consomme les stubs de C et **produit/installe** ses propres stubs
  (`com.cartati:switch-service:0.1.0-SNAPSHOT:stubs`) consommés ensuite par A.
- Dans le pipeline B, le stage « Contrats C→B→A » appelle `ci/cfl25-contracts.sh` avec
  `CFL25_ROLE=B` : B est bâti depuis le **checkout SCM testé** ; C et A sont les **compagnons
  épinglés** sur leurs SHA d'amorçage.

## Fichiers

- `cfl25-contracts.sh` — **runner** : exécute la chaîne complète C → B → A dans le job courant.
- `Cfl25Evidence.java` — **vérificateur** autonome (Java 21, sans dépendance, lancé en
  *source-launcher* `java ci/Cfl25Evidence.java …`). Lit POM effectifs, rapports Surefire, JAR de
  stubs et logs de résolution, puis produit des contrôles stricts.
- `README.md` — ce document.

> **Runner et vérificateur sont identiques** entre `cartati-issuer`, `cartati-switch` et
> `cartati-acquirer` (empreintes comparées lors de la préparation). Cette **duplication limitée**
> est assumée : elle évite d'introduire une bibliothèque Jenkins partagée (*Shared Library*) et ses
> dépendances de publication/approbation serveur. Seuls le `Jenkinsfile` et ce `README.md` diffèrent
> d'un dépôt à l'autre.

## Comportement du runner

1. **Chaîne entière C → B → A** dans **un seul job / un seul exécuteur**, séquentiellement. Aucun
   `build job:` en attente, aucun processus Maven en arrière-plan, aucun `-T`.
2. **Sélection des sources** (matrice d'épinglage) :

   | Job courant | C | B | A |
   |---|---|---|---|
   | C | checkout SCM candidat | B épinglé | A épinglé |
   | B | C épinglé | checkout SCM candidat | A épinglé |
   | A | C épinglé | B épinglé | checkout SCM candidat |

   Le dépôt courant suit son checkout SCM (il n'est **pas** figé sur son SHA d'amorçage) ; son HEAD
   réel est enregistré. Les compagnons sont clonés (HTTPS public) puis `checkout` sur leurs **SHA
   d'amorçage complets**, passés explicitement :
   `C=7b1911b…`, `B=fc99b82…`, `A=a14d660…`.
   Une **référence manquante ou invalide fait échouer l'étape** — **aucun fallback** silencieux vers
   `main`, `latest`, `+`, un cache ou une autre branche.
3. **Dépôt Maven neuf propre au run** (`CFL25_WORK/m2`), partagé par les trois étapes de **ce** run.
   Il est pré-rempli avec les **dépendances publiques** d'un cache dédié (`~/.cache/cartati-cfl25-m2`),
   mis à jour seulement après une chaîne verte. `com/cartati` en est **exclu à la lecture et à
   l'écriture**, et le runner s'arrête si un artefact CARTATI est présent avant l'étape C : les stubs
   testés viennent donc toujours du run. `~/.m2` n'est pas touché. Cache absent ou en erreur : tout est
   téléchargé, comme avant (`CFL25_DEPS_CACHE=off` pour forcer ce mode). Stub Runner reste en mode
   **LOCAL** (offline pour les stubs).
4. Par étape, sans `skipTests` :

   ```
   mvn -B -ntp -Dmaven.repo.local=$RUN_REPO -Pcontract-tests -pl issuer-service  -am clean install   # C produit/installe ses stubs
   mvn -B -ntp -Dmaven.repo.local=$RUN_REPO -Pcontract-tests -pl switch-service  -am clean install   # B consomme C, produit/installe ses stubs
   mvn -B -ntp -Dmaven.repo.local=$RUN_REPO -Pcontract-tests -pl merchant-service -am clean verify    # A consomme B
   ```

   Une étape ne démarre qu'après **réussite + validation des preuves** de la précédente ; sinon les
   suivantes sont marquées **NON EXECUTEE** et le code de sortie reste non nul.

## Contrôles du vérificateur (lecture XML réelle, pas de recherche de chaîne)

- **preflight** : lecture **namespace-aware** de l'effective-POM, sur le **build actif**
  (`project/build/plugins` et `project/dependencies`), **sans** confondre `pluginManagement`/
  `dependencyManagement` ni descendre dans `project/profiles`. Côté fournisseur : plugin SCC +
  `failOnNoContracts=true` + une **exécution** Surefire dont un `<include>` contient
  `*ContractVerifierTest` **et** `failIfNoTests=true`. Côté consommateur : `build-helper` ajoutant
  `../contract-tests/java`, dépendance active Stub Runner, et une **exécution** dont un `<include>`
  contient `*ConsumerContractTest` **et** `failIfNoTests=true`. Chaque exécution requise doit être
  **réellement exécutable** : liée au **goal `test`** et à une **phase ≠ `none`** (une exécution sans
  goals ou en `phase none` est refusée). Un `<exclude>` n'est **pas** un `<include>` ; le
  `failIfNoTests` du fournisseur ne valide **pas** l'exécution consommateur. Un simple avertissement
  Maven « profil inexistant » ne peut jamais donner du vert.
- **surefire** : agrégation par **nom de classe pleinement qualifié** (pas de somme d'homonymes) ;
  lecture des éléments `<testcase>` réels — cohérence `tests` ↔ nombre de `<testcase>` (un XML
  `tests=3` sans aucun `<testcase>` est **refusé**), cohérence des `<failure>/<error>/<skipped>` avec
  les attributs, **0 échec/erreur/ignoré**, **minima** C 10 / B 4 / B→C 6 / A→B 4, et **présence des
  méthodes requises** (`--require-case`) : un cas nouveau ne compense pas silencieusement un cas requis
  disparu.
- **stubs** : JAR `…:stubs` présent, mappings JSON comptés et comparés aux **contrats source
  réellement sélectionnés** (`--contracts-dir`), refus d'absence/contenu vide ; côté **B**, refus de
  tout `scenarioName`/`requiredScenarioState`/`newScenarioState` (stubs **séquentiels** interdits).
- **stubcompare** : le JAR **produit** (`target`) est comparé par **SHA-256** au JAR **installé** dans
  le dépôt du run **et** à sa **copie d'archive** (égalité **au sein du même run**). Aucune comparaison
  inter-run à une ancienne empreinte (les id/uuid WireMock et métadonnées de packaging varient).
- **resolution** : analyse d'une ligne du **logger `AetherStubDownloader`** `Resolved artifact [GAV]
  to CHEMIN` dont le **GAV complet à 5 composantes** (`groupId:artifactId:type:classifier:version`,
  p. ex. `com.cartati:issuer-service:jar:stubs:0.1.0-SNAPSHOT`) correspond exactement ; le chemin
  extrait est comparé **par égalité de chemin absolu normalisé** au JAR **exact** attendu dans le
  dépôt du run, avec contrôle d'existence au runtime. Sont **refusés** : mauvais `groupId`, mauvais
  `type`, autre artefact/version, une ligne d'un **autre logger** contenant « Resolved artifact », une
  simple mention du chemin, une valeur absente ou un `…/m2-wrong`.
- **xmlprops** : les XML consommateurs (A/B) doivent porter **`maven.repo.local` ET `localRepository`**
  égales (chemin absolu normalisé, **pas** `startsWith`) au dépôt du run.

GAV attendus : `com.cartati:issuer-service:0.1.0-SNAPSHOT:stubs`,
`com.cartati:switch-service:0.1.0-SNAPSHOT:stubs`. (Pas de `-X` ; pas de journalisation
d'environnement ni de credentials.)

## Publication et blocage (post `always`)

Le stage `Contrats C→B→A` est **hors du bloc `parallel`**, après les tests ordinaires et **avant**
les images/déploiement. Le dossier de preuves de **l'exécution courante** est fixé une seule fois
(`CFL25_RUN_REL = cfl25-ci-evidence/run-${BUILD_NUMBER}`) et **partagé** entre le lancement du runner,
`archiveArtifacts` et `junit` — **jamais** de glob `run-*` qui publierait d'anciens runs. Son
`post { always }` est un **`script { try … }`** :

1. tente `archiveArtifacts "${CFL25_RUN_REL}/**"` (`allowEmptyArchive: false`) ;
2. tente ensuite `junit` des **seuls XML de CONTRAT** du run (`allowEmptyResults: false`, globs
   `${CFL25_RUN_REL}/*/surefire/TEST-*ContractVerifierTest.xml` et `…ConsumerContractTest.xml`).

Les deux sont **tentés** (une erreur de l'un n'empêche pas l'autre) ; toute erreur (runner, collecte,
archivage ou publication) **re-propage** et laisse le build en **FAILURE** → `Images Docker` /
`Déploiement` (`when { branch 'main' }`) ne s'exécutent pas.

Les `junit` **ordinaires** sont désormais scopés aux **modules réels** (p. ex. A :
`merchant-service/target/…` + `socle/*/target/…`) et **non** `**/target/…`, pour ne pas ramasser les
checkouts de contrat (`cfl25-ci-work/…/src-*/*/target`) au build suivant. Les preuves de contrat
vivent sous `cfl25-ci-evidence/`, hors `target/`.

**Emplacement sous le workspace et propriété de l'exécution.** Le runner **accepte** des répertoires
dédiés sous le workspace Jenkins à condition qu'ils soient bornés aux **racines CI autorisées**
(`…/cfl25-ci-work/…` pour le travail, `…/cfl25-ci-evidence/…` pour les preuves, chemins normalisés,
**aucun composant `..`** — pas d'échappement de racine) et n'englobent jamais la source (il ne fait de
`rm` que dans son propre `WORK`). Il **refuse** un dossier
de preuve **non vide** (même sans `manifest.txt`), un `WORK` ou un dépôt Maven non neufs, **avant**
toute mutation. À la création, il dépose un **marqueur de propriété** `<evidence>/.run-owner` =
`CFL25_RUN_ID` (en CI : `BUILD_TAG`, identifiant neuf). Le `post` **ne publie que si** ce marqueur
correspond à `BUILD_TAG` : en cas de collision ou d'ancien contenu, **rien** n'est republié comme
preuve de ce run (aucun fallback sur un run antérieur), et le build reste en **FAILURE**.

> Les wrappers restent des modifications **locales et lisibles** du Jenkinsfile existant, via les
> étapes `sh` et `junit` déjà utilisées, plus un `archiveArtifacts` **à faire valider**. Aucune
> *Shared Library* Groovy ni plugin serveur supplémentaire n'est supposé approuvé.

## Ce qui reste à valider (hors de ce dépôt)

- **Publication Git** des branches/PR de ce lot CI : à décider par Safia après revue.
- **Chargement du Jenkinsfile, stratégie PR (head vs fusion provisoire), exécution CI réelle et
  conservation des artefacts** : à valider avec Malika. La stratégie Jenkins `head`/fusion
  provisoire n'est **pas** déduite de `CHANGE_BRANCH` seul ; une fusion provisoire, si retenue, doit
  inclure le candidat annoncé et être tracée distinctement.
- **Check requis côté B** (B ne liste aujourd'hui aucun check requis) et les
  **contournements/protections** : à valider par un administrateur.
- **Lots 4A/4B intégrés** : les PR #13 (B) et #28 (A) ont été fusionnées avant la publication de
  ce lot CI. Le « vert » antérieur ne prouve pas l’exécution des contrats ; leurs stages étaient
  commentés. Ces fusions ne démontrent donc pas le blocage du merge par les contrats.
- **PR fournisseur à venir** : le check doit exécuter les tests consommateurs sur les stubs
  candidats de la PR **avant** sa fusion. Le candidat testé, le résultat Jenkins et les protections
  GitHub doivent être identifiés ; une preuve locale ne démontre pas ce blocage.

Une preuve locale du runner **ne vaut pas** une exécution Jenkins ni un blocage de merge effectif.
