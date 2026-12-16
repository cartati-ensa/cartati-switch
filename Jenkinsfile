// Pipeline cartati-acquirer: CFL-27 (Jenkins) / CFL-28 (images) / CFL-29 (déploiement)
pipeline {
    agent any
    environment {
        REGISTRY = credentials('registry-url')   // ghcr.io
        ORG      = 'cartati-ensa'
        MODULES  = 'switch-service token-service fraud-service clearing-service'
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
                      echo "$P" | docker login "$REGISTRY" -u "$U" --password-stdin
                      for m in $MODULES; do
                        docker build -f $m/Dockerfile -t $REGISTRY/$ORG/$m:$TAG -t $REGISTRY/$ORG/$m:latest .
                        docker push $REGISTRY/$ORG/$m:$TAG
                        docker push $REGISTRY/$ORG/$m:latest
                      done
                    '''
                }
            }
        }
        stage('Déploiement') {
            when { branch 'main' }
            steps {
                // CFL-29 : décommenter quand /opt/cartati/deploy.sh de Tifawt est livré
                echo 'TODO CFL-29 : déploiement'
                // sh 'for m in $MODULES; do /opt/cartati/deploy.sh $m $TAG; done'
            }
        }
    }
}