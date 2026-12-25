import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
}

/*
 * Signature release : KINÉTIQ (fork de Cap) a ses propres clés, hors du dépôt : ../kinetiq-keys/signing.properties
 * (ou -Pkinetiq.signing=<dossier>). Jamais les clés de Cap (../coros-coach-keys) : autre application, autre lignée.
 * Avec un fichier lineageFile, la signature passe par signReleaseWithLineage (ancienne + nouvelle clé, lignée v3.1).
 * Sinon (CI, ou tant qu'aucune clé n'est créée), la release est signée avec la clé debug de la machine : l'APK ne
 * peut pas mettre à jour l'app signée avec les vraies clés. `./gradlew ci` le construit pour vérification seulement ;
 * assembleRelease, bundleRelease ou installRelease demandés directement échouent, sauf -Pkinetiq.debugSignedRelease=true.
 */
val signingDir: File = file(providers.gradleProperty("kinetiq.signing").getOrElse(rootProject.file("../kinetiq-keys").path))
val signingProps = Properties().apply {
    File(signingDir, "signing.properties").takeIf { it.isFile }?.inputStream()?.use { load(it) }
}
val rotatedSigning = signingProps.getProperty("lineageFile") != null
val allowDebugSignedRelease = providers.gradleProperty("kinetiq.debugSignedRelease").map { it.toBoolean() }.getOrElse(false)
if (!rotatedSigning && !allowDebugSignedRelease) {
    val releaseTasks = setOf("assembleRelease", "bundleRelease", "installRelease")
    val requested = gradle.startParameter.taskNames.map { it.substringAfterLast(':') }.filter { it in releaseTasks }
    check(requested.isEmpty()) {
        "${requested.joinToString()} : aucune clé de signature release dans $signingDir (signing.properties avec " +
            "lineageFile). L'APK serait signé avec la clé debug et ne pourrait pas mettre à jour l'app installée. " +
            "Pour un APK de vérification seulement : ./gradlew ci, ou -Pkinetiq.debugSignedRelease=true."
    }
}

val disableLocalModel = providers.gradleProperty("kinetiq.noLocalModel").map { it.toBoolean() }.getOrElse(false)
val hasLocalHrModel = !disableLocalModel && file("src/localModel/java/com/timot/coroscoach/agent/LocalHrAnomalyModel.kt").isFile
val hasLocalHrModelTest = hasLocalHrModel && file("src/localModelTest/java/com/timot/coroscoach/agent/LocalHrAnomalyModelTest.kt").isFile

android {
    namespace = "com.timot.coroscoach"
    compileSdk {
        version = release(37) {
            minorApiLevel = 2
        }
    }

    sourceSets {
        getByName("main") {
            kotlin.directories.add(if (hasLocalHrModel) "src/localModel/java" else "src/defaultModel/java")
        }
        if (hasLocalHrModelTest) {
            getByName("test") {
                kotlin.directories.add("src/localModelTest/java")
            }
        }
    }

    defaultConfig {
        applicationId = "com.timot.kinetiq"
        minSdk = 28
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
    }

    buildTypes {
        release {
            // R8 : code et ressources réduits (APK ~10x plus léger que le debug).
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Avec la lignée : APK non signé ici, signé ensuite par signReleaseWithLineage (ancienne + nouvelle clé).
            signingConfig = if (rotatedSigning) null else signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
        // SQLite des tests Robolectric par sqlite4java : la bibliothèque native par défaut (libandroid_runtime.dll,
        // extraite dans Temp) est bloquée par le contrôle d'application de Windows (constaté le 23/10/2026).
        unitTests.all {
            it.systemProperty("robolectric.sqliteMode", "LEGACY")
            // Classes de test réparties sur la moitié des cœurs, trois processus au plus (mémoire).
            it.maxParallelForks = (Runtime.getRuntime().availableProcessors() / 2).coerceIn(1, 3)
        }
    }

    // Une erreur de lint fait échouer `ci` ; les avertissements sont dans le rapport.
    lint {
        abortOnError = true
        checkDependencies = false
    }

    // App en français seul : les traductions des bibliothèques AndroidX ne partent pas dans l'APK.
    androidResources {
        localeFilters += "fr"
    }

    packaging {
        resources {
            excludes += setOf(
                "/META-INF/{AL2.0,LGPL2.1}",
                "/META-INF/INDEX.LIST",
                "/META-INF/DEPENDENCIES",
                "/META-INF/io.netty.versions.properties",
            )
        }
    }
}

kotlin {
    jvmToolchain(17)
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

/** Aligne puis signe l'APK release avec la lignée de clés (apksigner, build-tools le plus récent). */
abstract class SignWithLineage : DefaultTask() {
    @get:InputFile abstract val unsignedApk: RegularFileProperty
    @get:OutputFile abstract val signedApk: RegularFileProperty
    @get:Internal abstract val buildToolsRoot: DirectoryProperty
    @get:Internal abstract val keysDir: DirectoryProperty

    private fun run(env: Map<String, String>, vararg command: String) {
        val process = ProcessBuilder(*command).redirectErrorStream(true).apply { environment().putAll(env) }.start()
        val output = process.inputStream.bufferedReader().readText()
        check(process.waitFor() == 0) { "${File(command[0]).name} a échoué :\n$output" }
    }

    @TaskAction
    fun sign() {
        val dir = keysDir.get().asFile
        val p = Properties().apply { File(dir, "signing.properties").inputStream().use { load(it) } }
        fun key(name: String) = File(dir, p.getProperty(name)).path
        val windows = System.getProperty("os.name").startsWith("Windows")
        val tools = buildToolsRoot.get().asFile.listFiles().orEmpty().filter { it.isDirectory }
            .maxWithOrNull(compareBy<File>({ it.name.split('.').getOrNull(0)?.toIntOrNull() ?: 0 }, { it.name.split('.').getOrNull(1)?.toIntOrNull() ?: 0 }, { it.name.split('.').getOrNull(2)?.toIntOrNull() ?: 0 }))
            ?: error("Aucun build-tools dans ${buildToolsRoot.get().asFile}")
        val zipalign = File(tools, if (windows) "zipalign.exe" else "zipalign").path
        val apksigner = File(tools, if (windows) "apksigner.bat" else "apksigner").path
        val aligned = File(temporaryDir, "aligned.apk")
        val out = signedApk.get().asFile
        run(emptyMap(), zipalign, "-f", "-P", "16", "4", unsignedApk.get().asFile.path, aligned.path)
        // Mots de passe passés par variables d'environnement : absents de la ligne de commande.
        val env = mapOf(
            "CAP_OLD_STORE" to p.getProperty("oldStorePassword"), "CAP_OLD_KEY" to p.getProperty("oldKeyPassword"),
            "CAP_NEW_STORE" to p.getProperty("storePassword"), "CAP_NEW_KEY" to p.getProperty("keyPassword"),
        )
        run(
            env, apksigner, "sign",
            "--ks", key("oldStoreFile"), "--ks-key-alias", p.getProperty("oldKeyAlias"), "--ks-pass", "env:CAP_OLD_STORE", "--key-pass", "env:CAP_OLD_KEY",
            "--next-signer",
            "--ks", key("storeFile"), "--ks-key-alias", p.getProperty("keyAlias"), "--ks-pass", "env:CAP_NEW_STORE", "--key-pass", "env:CAP_NEW_KEY",
            "--lineage", key("lineageFile"),
            "--out", out.path, aligned.path,
        )
        run(emptyMap(), apksigner, "verify", "--min-sdk-version", "28", out.path)
        logger.lifecycle("APK release signé avec la lignée de clés : $out")
    }
}

/** Ce que vérifie la CI, lançable en local avant un commit : `./gradlew ci`. */
tasks.register("ci") {
    group = "verification"
    description = "Tests unitaires, lint et build release (R8)."
    dependsOn("testDebugUnitTest", "lintDebug", "assembleRelease")
    val debugSigned = !rotatedSigning
    doLast {
        if (debugSigned) logger.warn("APK release signé avec la clé debug : pour vérification seulement, pas à installer.")
    }
}

if (rotatedSigning) {
    val signRelease = tasks.register<SignWithLineage>("signReleaseWithLineage") {
        val apkDir = layout.buildDirectory.dir("outputs/apk/release")
        unsignedApk.set(apkDir.map { it.file("app-release-unsigned.apk") })
        signedApk.set(apkDir.map { it.file("app-release.apk") })
        buildToolsRoot.set(androidComponents.sdkComponents.sdkDirectory.map { it.dir("build-tools") })
        keysDir.set(signingDir)
        dependsOn("packageRelease")
    }
    tasks.matching { it.name == "assembleRelease" }.configureEach { finalizedBy(signRelease) }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.navigation.compose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons)
    debugImplementation(libs.androidx.compose.ui.tooling)
    // Activité vide qui héberge les écrans testés (build debug seulement).
    debugImplementation(libs.androidx.compose.ui.test.manifest)

    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)

    implementation(libs.androidx.work.runtime)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.androidx.browser)
    implementation(libs.tink.android)
    implementation(libs.glance.appwidget)

    implementation(libs.kotlinx.serialization.json)
    implementation(libs.ktor.client.core)
    implementation(libs.ktor.client.okhttp)
    implementation(libs.mcp.client)

    testImplementation(platform(libs.androidx.compose.bom))
    testImplementation(libs.androidx.compose.ui.test.junit4)
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.ktor.client.mock)
    testImplementation(libs.androidx.work.testing)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
}
