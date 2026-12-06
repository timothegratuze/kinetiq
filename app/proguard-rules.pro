# Règles R8 de Coach COROS.
# kotlinx.serialization, Ktor, Room, WorkManager, Glance et Tink fournissent leurs propres règles ;
# ici, seulement les avertissements sur des dépendances optionnelles jamais chargées sur Android.

# kotlin-logging (SDK MCP) sans implémentation slf4j : journalisation désactivée.
-dontwarn org.slf4j.**
# Annotations de compilation (Tink, Guava…).
-dontwarn com.google.errorprone.annotations.**
-dontwarn javax.annotation.**
# Fournisseurs TLS optionnels d'OkHttp.
-dontwarn org.bouncycastle.**
-dontwarn org.conscrypt.**
-dontwarn org.openjsse.**
# API JVM absentes d'Android, référencées par Ktor en mode debug.
-dontwarn java.lang.management.**
-dontwarn io.ktor.util.debug.**

# Messages d'erreur lisibles dans le journal technique.
-keepattributes SourceFile,LineNumberTable
