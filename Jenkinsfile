// Pipeline cartati-switch: CFL-27 (Jenkins) / CFL-28 (images) / CFL-29 (déploiement)
pipeline {
    agent any
    environment {
        REGISTRY = credentials('registry-url')   // ghcr.io
        ORG      = 'cartati-ensa'
        MODULES  = 'switch-service token-service'   // uniquement les modules qui existent (fraud/clearing : à ajouter avec leur Dockerfile)
    }
    stages {
        stage('Build') {
            steps { sh 'mvn -B clean package -DskipTests' }
        }
        stage('Tests') {
            steps { sh 'mvn -B verify' }
            post { always { junit allowEmptyResults: true, testResults: '**/target/surefire-reports/*.xml' } }
        }
        // CFL-25 : décommenter quand le profil contract-tests existe
        // stage('Tests de contrat') {
        //     steps { sh 'mvn -B -Pcontract-tests verify' }
        // }
        stage('Images Docker') {
            when { branch 'main' }
            steps {
                script { env.TAG = "b${env.BUILD_NUMBER}-${env.GIT_COMMIT.take(7)}" }
                withCredentials([usernamePassword(credentialsId: 'registry-credentials', usernameVariable: 'U', passwordVariable: 'P')]) {
                    sh '''
                      set -e
                      echo "$P" | docker login "$REGISTRY" -u "$U" --password-stdin
                      trap 'docker logout "$REGISTRY" >/dev/null 2>&1 || true' EXIT
                      # Le registre coupe parfois une requête (timeout réseau) : jusqu'à 3 essais par image.
                      push_retry() {
                        for i in 1 2 3; do
                          docker push "$1" && return 0
                          echo "Push de $1 échoué (essai $i/3), nouvel essai dans 15 s"
                          sleep 15
                        done
                        return 1
                      }
                      for m in $MODULES; do
                        # Le label relie le paquet ghcr.io au dépôt : il hérite des droits du dépôt (sinon « denied »)
                        docker build -f $m/Dockerfile \\
                          --label "org.opencontainers.image.source=https://github.com/cartati-ensa/cartati-switch" \\
                          -t $REGISTRY/$ORG/$m:$TAG -t $REGISTRY/$ORG/$m:latest .
                        push_retry "$REGISTRY/$ORG/$m:$TAG"
                        push_retry "$REGISTRY/$ORG/$m:latest"
                      done
                    '''
                }
            }
        }
        stage('Déploiement') {
            when { branch 'main' }
            steps {
                // CFL-29 : met à jour les conteneurs de la VM (voir cartati-acquirer/deploy/README.md).
                // Sans /opt/cartati/switch/.env sur la VM, le script ne déploie rien et le build reste vert.
                withCredentials([usernamePassword(credentialsId: 'registry-credentials', usernameVariable: 'U', passwordVariable: 'P')]) {
                    sh 'bash /opt/cartati/deploy/deploy.sh switch "$TAG"'
                }
            }
        }
    }
}
