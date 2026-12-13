// Pipeline cartati-switch — détails et mise en place : CFL-27 (Jenkins) / CFL-28 (images) / CFL-29 (déploiement)
pipeline {
    agent any
    environment {
        REGISTRY = credentials('acr-login-server')   // ex: cartatiacr.azurecr.io
        MODULES  = 'switch-service token-service'
        TAG      = "${env.BUILD_NUMBER}-${env.GIT_COMMIT?.take(7)}"
    }
    stages {
        stage('Build') {
            steps { sh 'mvn -B clean package -DskipTests' }
        }
        stage('Tests unitaires') {
            steps { sh 'mvn -B test' }
            post { always { junit allowEmptyResults: true, testResults: '**/target/surefire-reports/*.xml' } }
        }
        stage('Tests de contrat') {
            // CFL-25 : à brancher quand les contrats sont mergés
            steps { echo 'TODO CFL-25 : tests de contrat' }
        }
        stage('Images Docker') {
            when { branch 'main' }
            steps {
                withCredentials([usernamePassword(credentialsId: 'acr', usernameVariable: 'U', passwordVariable: 'P')]) {
                    sh '''
                      echo "$P" | docker login "$REGISTRY" -u "$U" --password-stdin
                      for m in $MODULES; do
                        docker build -f $m/Dockerfile -t $REGISTRY/$m:$TAG -t $REGISTRY/$m:latest .
                        docker push $REGISTRY/$m:$TAG
                        docker push $REGISTRY/$m:latest
                      done
                    '''
                }
            }
        }
        stage('Déploiement') {
            when { branch 'main' }
            // CFL-29 : ssh vers cartati-int puis deploy.sh
            steps { echo 'TODO CFL-29 : déploiement sur cartati-int' }
        }
    }
}
