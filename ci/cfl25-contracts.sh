#!/usr/bin/env bash
# CFL-25 — Runner des tests de contrat C -> B -> A (chaine complete dans UN job/executeur).
#
# Ce script DOIT rester identique entre cartati-issuer / cartati-switch / cartati-acquirer
# (empreinte comparee). Duplication limitee assumee : evite une bibliotheque Jenkins partagee.
#
# Chaine entiere C -> B -> A quel que soit le depot courant (CFL25_ROLE) :
#   - le depot courant est bati depuis le checkout SCM reellement teste (jamais remplace par son
#     SHA d'amorçage) ;
#   - les deux compagnons sont clones puis epingles sur leurs SHA d'amorçage COMPLETS (40 hex) ;
#     HEAD==SHA est verifie apres checkout ; reference manquante/invalide/branche => echec, sans
#     fallback (main/latest/cache).
# C produit/installe ses stubs ; B consomme C puis produit/installe ses stubs ; A consomme B.
# Depot Maven NEUF propre au run, partage par les 3 etapes ; ~/.m2 et settings.xml jamais touches.
# Il est pre-rempli avec les seules dependances PUBLIQUES d'un cache dedie (jamais com/cartati) : les
# stubs testes viennent donc toujours de CE run, mais Maven ne retelecharge pas tout a chaque fois.
# Mode LOCAL de Stub Runner (offline pour les stubs) ; Maven peut telecharger les deps publiques.
#
# Entrees (variables d'environnement) :
#   CFL25_ROLE          C|B|A — depot courant (suit le checkout SCM)        [requis]
#   CFL25_CURRENT_SRC   arbre du depot courant au SHA teste                 [requis]
#   CFL25_EVIDENCE_DIR  dossier de preuves NEUF de CE run                   [requis]
#   CFL25_C_REF/B_REF/A_REF  SHA complets (40 hex) d'amorçage des compagnons [requis]
#   CFL25_C_URL/B_URL/A_URL  sources des compagnons (defaut: HTTPS publics)
#   CFL25_WORK          dossier de travail NEUF du run (defaut: EVID/work)
#   CFL25_DEPS_CACHE    cache des dependances publiques (defaut: ~/.cache/cartati-cfl25-m2 ; "off" = sans)
#   CFL25_DEPS_CACHE_MAX_MB  taille au-dela de laquelle le cache est vide (defaut: 1500)
#
# Code de sortie non nul des qu'une etape (Maven ou controle) echoue ; les XML/diagnostics
# disponibles sont tout de meme collectes ; les etapes suivantes sont NON_EXECUTEE.

set -u -o pipefail   # pas de set -e : on gere les echecs explicitement (collecte avant propagation)

HERE="$(cd "$(dirname "$0")" && pwd)"
VERIFIER="$HERE/Cfl25Evidence.java"

ROLE="${CFL25_ROLE:?CFL25_ROLE requis (C|B|A)}"
CURRENT_SRC="${CFL25_CURRENT_SRC:?CFL25_CURRENT_SRC requis}"
EVID="${CFL25_EVIDENCE_DIR:?CFL25_EVIDENCE_DIR requis}"
WORK="${CFL25_WORK:-$EVID/work}"
C_REF="${CFL25_C_REF:?CFL25_C_REF requis}"
B_REF="${CFL25_B_REF:?CFL25_B_REF requis}"
A_REF="${CFL25_A_REF:?CFL25_A_REF requis}"
C_URL="${CFL25_C_URL:-https://github.com/cartati-ensa/cartati-issuer.git}"
B_URL="${CFL25_B_URL:-https://github.com/cartati-ensa/cartati-switch.git}"
A_URL="${CFL25_A_URL:-https://github.com/cartati-ensa/cartati-acquirer.git}"

die(){ echo "[cfl25][FATAL] $*" >&2; exit 3; }
is_sha(){ printf '%s' "$1" | grep -Eq '^[0-9a-f]{40}$'; }
is_abs(){ case "$1" in /*) return 0;; *) return 1;; esac; }
dir_empty(){ [ ! -e "$1" ] || [ -z "$(ls -A "$1" 2>/dev/null)" ]; }
# Normalisation lexicale (sans exiger l'existence) : // -> / , /./ -> / , sans slash final.
canon(){ printf '%s' "$1" | sed -e 's#//*#/#g' -e 's#/\./#/#g' -e 's#/*$##'; }

# --- Validation des entrees (avant toute creation/suppression) ---------------------------------
case "$ROLE" in C|B|A) ;; *) die "CFL25_ROLE invalide: '$ROLE' (attendu C|B|A)";; esac
is_sha "$C_REF" || die "CFL25_C_REF n'est pas un SHA complet (40 hex): '$C_REF' (une branche est refusee)"
is_sha "$B_REF" || die "CFL25_B_REF n'est pas un SHA complet (40 hex): '$B_REF'"
is_sha "$A_REF" || die "CFL25_A_REF n'est pas un SHA complet (40 hex): '$A_REF'"
is_abs "$EVID" || die "CFL25_EVIDENCE_DIR doit etre absolu: '$EVID'"
is_abs "$WORK" || die "CFL25_WORK doit etre absolu: '$WORK'"
is_abs "$CURRENT_SRC" || die "CFL25_CURRENT_SRC doit etre absolu: '$CURRENT_SRC'"
# Refus d'un composant de chemin EXACTEMENT egal a '..' AVANT toute mutation : canon() ne resout pas
# les '..', donc un motif .../cfl25-ci-work/../../escaped satisferait le bornage tout en s'echappant
# de la racine CI. On examine le chemin encadre de slash ; un nom ordinaire contenant des points
# (p. ex. a..b) n'est PAS un composant '..'.
for pth in "$CURRENT_SRC" "$WORK" "$EVID"; do
  case "/$pth/" in */../*) die "composant '..' interdit dans le chemin (echappement de racine possible): '$pth'";; esac
done
git -C "$CURRENT_SRC" rev-parse --is-inside-work-tree >/dev/null 2>&1 || die "CFL25_CURRENT_SRC n'est pas un arbre de travail git: '$CURRENT_SRC'"
# Bornage aux RACINES CI autorisees (compatible avec un placement sous le workspace Jenkins) :
# WORK sous .../cfl25-ci-work/… et EVID sous .../cfl25-ci-evidence/… (chemins normalises).
CWORK="$(canon "$WORK")"; CEVID="$(canon "$EVID")"; CSRC="$(canon "$CURRENT_SRC")"
case "$CWORK" in */cfl25-ci-work/*) ;; *) die "CFL25_WORK hors racine CI autorisee (attendu .../cfl25-ci-work/…): $WORK";; esac
case "$CEVID" in */cfl25-ci-evidence/*) ;; *) die "CFL25_EVIDENCE_DIR hors racine CI autorisee (attendu .../cfl25-ci-evidence/…): $EVID";; esac
# Ne JAMAIS englober la source : CURRENT_SRC ne doit pas etre a l'interieur de WORK/EVID (rm source interdit).
case "$CSRC/" in "$CWORK"/*) die "CURRENT_SRC serait a l'interieur de CFL25_WORK (rm source interdit)";; esac
case "$CSRC/" in "$CEVID"/*) die "CURRENT_SRC serait a l'interieur de CFL25_EVIDENCE_DIR (rm source interdit)";; esac
# Refus de dossiers reutilises AVANT toute mutation (ne jamais publier d'anciennes preuves comme neuves).
dir_empty "$EVID" || die "dossier de preuve deja utilise/non vide: $EVID"
dir_empty "$WORK" || die "dossier de travail deja utilise/non vide: $WORK"

RUN_REPO="$WORK/m2"
dir_empty "$RUN_REPO" || die "depot Maven du run non vide (reutilisation interdite): $RUN_REPO"
mkdir -p "$WORK" "$RUN_REPO" "$EVID" || die "creation des dossiers du run impossible"
# Marqueur de PROPRIETE de l'execution (partage avec le post Jenkins) : empeche de publier le
# contenu d'un ancien run en cas de collision. CFL25_RUN_ID = identifiant neuf (BUILD_TAG en CI).
printf '%s\n' "${CFL25_RUN_ID:-local-$$-$(date +%s)}" > "$EVID/.run-owner"

MANIFEST="$EVID/manifest.txt"
: > "$MANIFEST"
log(){ echo "[cfl25] $*" | tee -a "$MANIFEST"; }
MVN=(mvn -B -ntp "-Dmaven.repo.local=$RUN_REPO" -Pcontract-tests)

log "================ CFL-25 runner contrats C -> B -> A ================"
log "role(courant)=$ROLE   evidence=$EVID"
log "depot courant : $CURRENT_SRC  HEAD(reel)=$(git -C "$CURRENT_SRC" rev-parse HEAD 2>/dev/null)"
log "refs d'amorçage compagnons : C=$C_REF  B=$B_REF  A=$A_REF"
log "urls compagnons : C=$C_URL  B=$B_URL  A=$A_URL"
# Metadonnees PR reellement disponibles (ne rien inventer ; a valider avec Malika).
log "PR (Jenkins si present) : CHANGE_ID=${CHANGE_ID:-<non fourni>} CHANGE_TARGET=${CHANGE_TARGET:-<non fourni>} CHANGE_BRANCH=${CHANGE_BRANCH:-<non fourni>}"
log "    NB: SHA candidat PR / strategie head vs fusion provisoire = A VALIDER avec Malika (non verifie ici)."
log "empreintes outils CI : runner=$(shasum -a 256 "$0" | awk '{print $1}')  verificateur=$(shasum -a 256 "$VERIFIER" | awk '{print $1}')"
log "java : $(java -version 2>&1 | head -1)"
log "mvn  : $(mvn -v 2>&1 | head -1)"
log "RUN_REPO=$RUN_REPO (neuf, propre au run ; com/cartati jamais repris d'un cache)"

# --- Cache des dependances publiques -----------------------------------------------------------
# Simple accelerateur : absent, vide ou en erreur, le run telecharge tout comme avant. com/cartati en
# est exclu a la lecture ET a l'ecriture. Verrou : lectures partagees, ecriture exclusive (2 builds
# Jenkins peuvent tourner en meme temps).
DEPS_CACHE="${CFL25_DEPS_CACHE:-${HOME:-/tmp}/.cache/cartati-cfl25-m2}"
DEPS_CACHE_MAX_MB="${CFL25_DEPS_CACHE_MAX_MB:-1500}"
DEPS_LOCK="$DEPS_CACHE.lock"
if [ "$DEPS_CACHE" != off ]; then
  if ! is_abs "$DEPS_CACHE" || ! command -v flock >/dev/null 2>&1 || ! mkdir -p "$DEPS_CACHE" 2>/dev/null; then
    log "cache dependances : indisponible -> telechargement complet"; DEPS_CACHE=off
  fi
fi

copy_deps(){ # $1=source $2=destination ; tout sauf com/cartati et les telechargements inacheves
  ( cd "$1" && tar -cf - --exclude='./com/cartati' --exclude='*.lastUpdated' --exclude='*.part' --exclude='*.lock' . ) \
    | tar -xf - -C "$2"
}

seed_deps(){
  [ "$DEPS_CACHE" != off ] || return 0
  if ( flock -s -w 120 9 && copy_deps "$DEPS_CACHE" "$RUN_REPO" ) 9>"$DEPS_LOCK"; then
    log "cache dependances : $(du -sm "$RUN_REPO" | cut -f1) Mo repris de $DEPS_CACHE"
  else
    log "cache dependances : lecture ECHEC -> telechargement complet"
    rm -rf "$RUN_REPO"; mkdir -p "$RUN_REPO"
  fi
  # Garantie CFL-25 : aucun artefact CARTATI avant la premiere etape du run.
  [ ! -e "$RUN_REPO/com/cartati" ] || die "com/cartati present dans le depot du run avant l'etape C"
}

save_deps(){ # appele seulement si la chaine est verte
  [ "$DEPS_CACHE" != off ] || return 0
  local next="$DEPS_CACHE.next"
  if ( flock -x -w 120 9 || exit 1
       rm -rf "$next"; mkdir -p "$next" || exit 1
       copy_deps "$RUN_REPO" "$next" || { rm -rf "$next"; exit 1; }
       [ "$(du -sm "$next" | cut -f1)" -le "$DEPS_CACHE_MAX_MB" ] || { rm -rf "$next"; mkdir -p "$next"; }
       rm -rf "$DEPS_CACHE" && mv "$next" "$DEPS_CACHE" ) 9>"$DEPS_LOCK"; then
    log "cache dependances : a jour ($(du -sm "$DEPS_CACHE" | cut -f1) Mo)"
  else
    log "cache dependances : ecriture ignoree (sans effet sur le resultat des contrats)"
  fi
}
seed_deps

STATUS_C=NON_EXECUTEE; STATUS_B=NON_EXECUTEE; STATUS_A=NON_EXECUTEE
set_status(){ case "$1" in C) STATUS_C="$2";; B) STATUS_B="$2";; A) STATUS_A="$2";; esac; }
CHAIN_OK=1

prepare_src(){ # $1=C|B|A -> imprime le chemin source sur la DERNIERE ligne
  local repo="$1" dest="$WORK/src-$repo" url ref head
  case "$dest/" in "$WORK"/*) ;; *) log "[$repo] chemin de travail hors WORK -> abandon"; return 1;; esac
  rm -rf "$dest"; mkdir -p "$dest"
  if [ "$repo" = "$ROLE" ]; then
    ( cd "$CURRENT_SRC" && git archive HEAD ) | tar -x -C "$dest" || return 1
    head="$(git -C "$CURRENT_SRC" rev-parse HEAD)"
    log "[$repo] source = checkout SCM COURANT (candidat), HEAD=$head (non epingle sur son ref d'amorçage)"
  else
    case "$repo" in C) url="$C_URL"; ref="$C_REF";; B) url="$B_URL"; ref="$B_REF";; A) url="$A_URL"; ref="$A_REF";; esac
    git clone --quiet "$url" "$dest" || { log "[$repo] clone echoue: $url"; return 1; }
    git -C "$dest" checkout --quiet "$ref" 2>/dev/null || { log "[$repo] reference invalide/absente: '$ref' (pas de fallback)"; return 1; }
    head="$(git -C "$dest" rev-parse HEAD)"
    [ "$head" = "$ref" ] || { log "[$repo] HEAD($head) != ref d'amorçage demande ($ref)"; return 1; }
    log "[$repo] source = COMPAGNON epingle ref=$ref, HEAD=$head (verifie ==ref)"
  fi
  echo "$dest"
}

collect_surefire(){ # $1=src $2=module $3=out  ; collecte TOUJOURS (meme si build rouge)
  local src="$1" module="$2" out="$3" sr="$src/$module/target/surefire-reports"
  mkdir -p "$out/surefire" || { log "[collecte] mkdir surefire impossible"; return 1; }
  if [ -d "$sr" ]; then
    if ls "$sr"/TEST-*.xml >/dev/null 2>&1; then
      cp "$sr"/TEST-*.xml "$out/surefire/" || { log "[collecte] copie XML ECHEC (erreur visible)"; return 1; }
      log "[collecte] $(ls "$out/surefire"/TEST-*.xml 2>/dev/null | wc -l | tr -d ' ') XML Surefire copies pour $module"
    else
      log "[collecte] AUCUN TEST-*.xml dans $sr"
    fi
  else
    log "[collecte] repertoire surefire absent: $sr"
  fi
  return 0
}

run_step(){ # $1=repo $2=module $3=goal(install|verify)
  local repo="$1" module="$2" goal="$3" out="$EVID/$repo"; mkdir -p "$out"
  log "---------------- ETAPE $repo ($module, $goal) ----------------"
  local src; src="$(prepare_src "$repo" | tail -1)" || { log "[$repo] preparation source ECHEC"; return 1; }

  # Preflight : profil contract-tests ACTIF et bien configure (lecture XML du build effectif).
  ( cd "$src" && "${MVN[@]}" -q help:effective-pom -pl "$module" "-Doutput=$out/effective-pom.xml" ) >"$out/effective-pom.log" 2>&1 \
      || { log "[$repo] generation effective-pom ECHEC"; return 1; }
  java "$VERIFIER" preflight --effective-pom "$out/effective-pom.xml" --role "$repo" | tee "$out/preflight.txt"
  [ "${PIPESTATUS[0]}" -eq 0 ] || { log "[$repo] PREFLIGHT ECHEC"; return 1; }

  # Build reel, sans skip.
  log "[$repo] mvn ${MVN[*]} -pl $module -am clean $goal"
  ( cd "$src" && "${MVN[@]}" -pl "$module" -am clean "$goal" ) >"$out/build.log" 2>&1
  local rc=$?
  log "[$repo] exit Maven = $rc"

  # COLLECTE TOUJOURS (meme si Maven rouge), AVANT de propager l'echec.
  collect_surefire "$src" "$module" "$out" || { log "[$repo] COLLECTE ECHEC (visible, non masque)"; return 1; }
  [ $rc -eq 0 ] || { log "[$repo] BUILD MAVEN ECHEC (exit=$rc, XML disponibles collectes)"; return 1; }

  postcheck_"$repo" "$src" "$module" "$out" || { log "[$repo] CONTROLES POST-ETAPE ECHEC"; return 1; }
  log "[$repo] ETAPE OK"
  return 0
}

# Verifie et archive le JAR de stubs : produit (target) == installe (depot du run) == archive.
check_and_archive_stub(){ # $1=repo $2=src $3=module $4=artifact $5=out
  local repo="$1" src="$2" module="$3" artifact="$4" out="$5"
  local installed="$RUN_REPO/com/cartati/$artifact/0.1.0-SNAPSHOT/$artifact-0.1.0-SNAPSHOT-stubs.jar"
  local produced; produced="$(ls "$src/$module/target/"*-stubs.jar 2>/dev/null | head -1)"
  local archive="$out/$artifact-0.1.0-SNAPSHOT-stubs.jar"
  [ -n "$produced" ] && [ -f "$installed" ] && cp "$installed" "$archive" 2>/dev/null
  java "$VERIFIER" stubcompare --produced "${produced:-/absent}" --installed "$installed" --archive "$archive" | tee "$out/check-stubcompare.txt"
  [ "${PIPESTATUS[0]}" -eq 0 ] || return 1
}

postcheck_C(){
  local src="$1" module="$2" out="$3"
  java "$VERIFIER" surefire --dir "$out/surefire" \
       --expect com.cartati.issuer.contract.IssuerContractVerifierTest:10 \
       --require-case com.cartati.issuer.contract.IssuerContractVerifierTest#validate_authorization_approved \
       --require-case com.cartati.issuer.contract.IssuerContractVerifierTest#validate_authorization_declined \
       --require-case com.cartati.issuer.contract.IssuerContractVerifierTest#validate_authorization_invalid_amount \
       --require-case com.cartati.issuer.contract.IssuerContractVerifierTest#validate_authorization_otp_pending \
       --require-case com.cartati.issuer.contract.IssuerContractVerifierTest#validate_authorization_txid_mismatch \
       --require-case com.cartati.issuer.contract.IssuerContractVerifierTest#validate_otp_card_blocked \
       --require-case com.cartati.issuer.contract.IssuerContractVerifierTest#validate_otp_invalid_final \
       --require-case com.cartati.issuer.contract.IssuerContractVerifierTest#validate_otp_state_expired \
       --require-case com.cartati.issuer.contract.IssuerContractVerifierTest#validate_otp_valid \
       --require-case com.cartati.issuer.contract.IssuerContractVerifierTest#validate_otp_wrong_then_pending | tee "$out/check-surefire.txt"
  [ "${PIPESTATUS[0]}" -eq 0 ] || return 1
  # Contrats OTP multi-etapes de C possiblement statefuls -> pas de --no-scenario ici.
  java "$VERIFIER" stubs --jar "$RUN_REPO/com/cartati/issuer-service/0.1.0-SNAPSHOT/issuer-service-0.1.0-SNAPSHOT-stubs.jar" \
       --gav com.cartati:issuer-service:0.1.0-SNAPSHOT:stubs --min-mappings 10 \
       --contracts-dir "$src/contract-tests/contracts/issuer" | tee "$out/check-stubs.txt"
  [ "${PIPESTATUS[0]}" -eq 0 ] || return 1
  check_and_archive_stub C "$src" "$module" issuer-service "$out" || return 1
}

postcheck_B(){
  local src="$1" module="$2" out="$3"
  java "$VERIFIER" surefire --dir "$out/surefire" \
       --expect com.cartati.switching.contract.SwitchContractVerifierTest:4 \
       --expect com.cartati.consumer.IssuerClientConsumerContractTest:6 \
       --require-case com.cartati.switching.contract.SwitchContractVerifierTest#validate_authorization_approved \
       --require-case com.cartati.switching.contract.SwitchContractVerifierTest#validate_authorization_declined \
       --require-case com.cartati.switching.contract.SwitchContractVerifierTest#validate_authorization_otp_pending \
       --require-case com.cartati.switching.contract.SwitchContractVerifierTest#validate_capture_captured \
       --require-case com.cartati.consumer.IssuerClientConsumerContractTest#autorisation_acceptee_est_correctement_deserialisee \
       --require-case com.cartati.consumer.IssuerClientConsumerContractTest#refus_metier_est_une_reponse_200_pas_une_exception_http \
       --require-case com.cartati.consumer.IssuerClientConsumerContractTest#attente_otp_est_correctement_deserialisee \
       --require-case com.cartati.consumer.IssuerClientConsumerContractTest#soumission_otp_correct_est_correctement_deserialisee \
       --require-case com.cartati.consumer.IssuerClientConsumerContractTest#lecture_etat_otp_expire_est_correctement_deserialisee \
       --require-case com.cartati.consumer.IssuerClientConsumerContractTest#montant_invalide_produit_une_erreur_http_400_problem_json | tee "$out/check-surefire.txt"
  [ "${PIPESTATUS[0]}" -eq 0 ] || return 1
  java "$VERIFIER" resolution --log "$out/build.log" --group com.cartati --artifact issuer-service --type jar --classifier stubs --version 0.1.0-SNAPSHOT \
       --expect-jar "$RUN_REPO/com/cartati/issuer-service/0.1.0-SNAPSHOT/issuer-service-0.1.0-SNAPSHOT-stubs.jar" --check-exists | tee "$out/check-resolution.txt"
  [ "${PIPESTATUS[0]}" -eq 0 ] || return 1
  java "$VERIFIER" xmlprops --xml "$out/surefire/TEST-com.cartati.consumer.IssuerClientConsumerContractTest.xml" \
       --require-prop-eq "maven.repo.local=$RUN_REPO" --require-prop-eq "localRepository=$RUN_REPO" | tee "$out/check-xmlprops.txt"
  [ "${PIPESTATUS[0]}" -eq 0 ] || return 1
  java "$VERIFIER" stubs --jar "$RUN_REPO/com/cartati/switch-service/0.1.0-SNAPSHOT/switch-service-0.1.0-SNAPSHOT-stubs.jar" \
       --gav com.cartati:switch-service:0.1.0-SNAPSHOT:stubs --min-mappings 4 --no-scenario \
       --contracts-dir "$src/contract-tests/contracts/switch" | tee "$out/check-stubs.txt"
  [ "${PIPESTATUS[0]}" -eq 0 ] || return 1
  check_and_archive_stub B "$src" "$module" switch-service "$out" || return 1
}

postcheck_A(){
  local src="$1" module="$2" out="$3"
  java "$VERIFIER" surefire --dir "$out/surefire" \
       --expect com.cartati.consumer.SwitchClientConsumerContractTest:4 \
       --require-case com.cartati.consumer.SwitchClientConsumerContractTest#autorisation_acceptee_est_correctement_deserialisee \
       --require-case com.cartati.consumer.SwitchClientConsumerContractTest#refus_metier_est_une_reponse_200_pas_une_exception_http \
       --require-case com.cartati.consumer.SwitchClientConsumerContractTest#attente_otp_est_correctement_deserialisee \
       --require-case com.cartati.consumer.SwitchClientConsumerContractTest#capture_totale_est_correctement_deserialisee | tee "$out/check-surefire.txt"
  [ "${PIPESTATUS[0]}" -eq 0 ] || return 1
  java "$VERIFIER" resolution --log "$out/build.log" --group com.cartati --artifact switch-service --type jar --classifier stubs --version 0.1.0-SNAPSHOT \
       --expect-jar "$RUN_REPO/com/cartati/switch-service/0.1.0-SNAPSHOT/switch-service-0.1.0-SNAPSHOT-stubs.jar" --check-exists | tee "$out/check-resolution.txt"
  [ "${PIPESTATUS[0]}" -eq 0 ] || return 1
  java "$VERIFIER" xmlprops --xml "$out/surefire/TEST-com.cartati.consumer.SwitchClientConsumerContractTest.xml" \
       --require-prop-eq "maven.repo.local=$RUN_REPO" --require-prop-eq "localRepository=$RUN_REPO" | tee "$out/check-xmlprops.txt"
  [ "${PIPESTATUS[0]}" -eq 0 ] || return 1
}

for spec in "C issuer-service install" "B switch-service install" "A merchant-service verify"; do
  set -- $spec; repo="$1"; module="$2"; goal="$3"
  if [ "$CHAIN_OK" -eq 1 ]; then
    if run_step "$repo" "$module" "$goal"; then set_status "$repo" OK; else set_status "$repo" ECHEC; CHAIN_OK=0; fi
  else
    log "[$repo] NON EXECUTEE (etape precedente en echec)"
  fi
done

log "================ BILAN : C=$STATUS_C B=$STATUS_B A=$STATUS_A ================"
[ "$CHAIN_OK" -eq 1 ] || exit 1
save_deps
log "Chaine C -> B -> A VERTE."
