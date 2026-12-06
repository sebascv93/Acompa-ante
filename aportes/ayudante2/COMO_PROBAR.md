# Probar AnswerMatcher en la caja (sin Android)
Herramientas descargadas en `/workspace/acompanante/.tools-ayudante2/` (JDK 17, kotlinc 1.9.24, JUnit; se pueden borrar).
```
T=/workspace/acompanante/.tools-ayudante2
export PATH=$T/jdk-17.0.21.1+2/bin:$T/kotlinc/bin:$PATH
kotlinc -cp $T/junit.jar src/main/kotlin/com/acompanante/voz/AnswerMatcher.kt src/test/kotlin/com/acompanante/voz/AnswerMatcherTest.kt -d /tmp/out
java -cp /tmp/out:$T/junit.jar:$T/hc.jar:$T/kotlinc/lib/kotlin-stdlib.jar org.junit.runner.JUnitCore com.acompanante.voz.AnswerMatcherTest
```
En Gradle: `./gradlew testDebugUnitTest`.
