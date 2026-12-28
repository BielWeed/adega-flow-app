package com.barberflow.app.messaging

import com.barberflow.app.BuildConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Document
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * O que o manifesto precisa declarar para o aviso, o vigia e o modo "robô ligado" (spec B e C) e a regra de ouro da
 * spec: NENHUM código além do KeepAlive depende de o serviço existir. Lê os arquivos-fonte; roda em qualquer máquina.
 */
class ManifestContractTest {
    private val moduleDir: File = listOf(File("."), File("android-app")).first { File(it, "src/main/AndroidManifest.xml").isFile }
    private val manifest: String = File(moduleDir, "src/main/AndroidManifest.xml").readText()
    private val sources: List<File> = File(moduleDir, "src/main/java").walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()

    @Test fun `manifest requests exactly the permissions the alert, the watchdog and the service need`() {
        for (permission in listOf(
            "android.permission.POST_NOTIFICATIONS",
            "android.permission.RECEIVE_BOOT_COMPLETED",
            "android.permission.FOREGROUND_SERVICE",
            "android.permission.FOREGROUND_SERVICE_SPECIAL_USE",
        )) {
            assertTrue("falta $permission", manifest.contains("""<uses-permission android:name="$permission"/>"""))
        }
        assertFalse("alarme exato não é necessário (setAndAllowWhileIdle)", manifest.contains("SCHEDULE_EXACT_ALARM"))
        assertFalse(manifest.contains("USE_EXACT_ALARM"))
    }

    @Test fun `manifest declares WAKE_LOCK for replies while the screen is off`() {
        assertTrue(
            "falta android.permission.WAKE_LOCK",
            manifest.contains("""<uses-permission android:name="android.permission.WAKE_LOCK"/>"""),
        )
    }

    @Test fun `RoboLigadoService is a private specialUse foreground service in the same process with the approved subtype`() {
        val service = Regex("""<service android:name="\.messaging\.RoboLigadoService"[^>]*>.*?</service>""", RegexOption.DOT_MATCHES_ALL)
            .find(manifest)?.value ?: error("RoboLigadoService não está no manifesto")
        assertTrue(service.contains("""android:exported="false""""))
        assertTrue(service.contains("""android:foregroundServiceType="specialUse""""))
        assertFalse("mesmo processo", service.contains("android:process"))
        assertTrue(
            service.contains(
                """<property android:name="android.app.PROPERTY_SPECIAL_USE_FGS_SUBTYPE" android:value="Mantém o atendimento automático do WhatsApp Business da adega"/>""",
            ),
        )
    }

    @Test fun `watchdog receiver is private and listens only to boot, package replaced and clock changes`() {
        val receiver = Regex("""<receiver android:name="\.messaging\.RobotWatchdogReceiver"[^>]*>.*?</receiver>""", RegexOption.DOT_MATCHES_ALL)
            .find(manifest)?.value ?: error("RobotWatchdogReceiver não está no manifesto")
        assertTrue(receiver.contains("""android:exported="false""""))
        assertTrue(receiver.contains("android.intent.action.BOOT_COMPLETED"))
        assertTrue(receiver.contains("android.intent.action.MY_PACKAGE_REPLACED"))
        assertTrue("a data corrigida religa o vigia", receiver.contains("android.intent.action.TIME_SET"))
        assertFalse("o alarme é explícito, sem filtro", receiver.contains(RobotWatchdog.ACTION_TICK))
    }

    @Test fun `the build flag exists and defaults to on`() {
        val gradle = File(moduleDir, "build.gradle.kts").readText()
        assertFalse("decisão: distribuição via propriedade -Pdistribuicao, sem productFlavors", gradle.contains("productFlavors"))
        assertTrue(
            "bloco de distribuição por propriedade ausente",
            gradle.contains("""val distribuicao = providers.gradleProperty("distribuicao").orElse("apk").get()"""),
        )
        assertTrue(gradle.contains("""val playBuild = distribuicao == "play""""))
        assertTrue(gradle.contains("""targetSdk = if (playBuild) 36 else 35"""))

        val flagsBlock = Regex(
            """if \(playBuild\) \{([^{}]*KEEP_ALIVE_FGS[^{}]*)\} else \{([^{}]*KEEP_ALIVE_FGS[^{}]*)\}""",
            RegexOption.DOT_MATCHES_ALL,
        ).find(gradle) ?: error("bloco if (playBuild) { ... } else { ... } de BuildConfig não encontrado")
        val playBranch = flagsBlock.groupValues[1]
        val apkBranch = flagsBlock.groupValues[2]

        assertTrue(playBranch.contains("""buildConfigField("boolean", "KEEP_ALIVE_FGS", "false")"""))
        assertTrue(playBranch.contains("""buildConfigField("boolean", "PLAY_DISTRIBUTION", "true")"""))
        assertTrue(playBranch.contains("""buildConfigField("boolean", "SELF_UPDATE_ENABLED", "false")"""))
        assertTrue(playBranch.contains("""buildConfigField("boolean", "DIRECT_BATTERY_EXEMPTION", "false")"""))

        assertTrue(apkBranch.contains("""buildConfigField("boolean", "KEEP_ALIVE_FGS", "true")"""))
        assertTrue(apkBranch.contains("""buildConfigField("boolean", "PLAY_DISTRIBUTION", "false")"""))
        assertTrue(apkBranch.contains("""buildConfigField("boolean", "SELF_UPDATE_ENABLED", "true")"""))
        assertTrue(apkBranch.contains("""buildConfigField("boolean", "DIRECT_BATTERY_EXEMPTION", "true")"""))

        assertTrue(gradle.contains("""sourceSets.getByName("debug").manifest.srcFile("src/play/AndroidManifest.xml")"""))
        assertTrue(gradle.contains("""sourceSets.getByName("release").manifest.srcFile("src/play/AndroidManifest.xml")"""))
        assertFalse("src/debug/AndroidManifest.xml conflitaria com o overlay play", File(moduleDir, "src/debug/AndroidManifest.xml").exists())
        assertFalse("src/release/AndroidManifest.xml conflitaria com o overlay play", File(moduleDir, "src/release/AndroidManifest.xml").exists())
    }

    @Test fun `play manifest overlay removes every prohibited permission and component using exact main manifest names`() {
        val playManifestFile = File(moduleDir, "src/play/AndroidManifest.xml")
        assertTrue("falta android-app/src/play/AndroidManifest.xml", playManifestFile.isFile)

        val factory = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
        val mainDoc = factory.newDocumentBuilder().parse(File(moduleDir, "src/main/AndroidManifest.xml"))
        val playDoc = factory.newDocumentBuilder().parse(playManifestFile)

        fun elements(doc: Document, tag: String): List<Element> {
            val nodes = doc.getElementsByTagName(tag)
            return (0 until nodes.length).map { nodes.item(it) as Element }
        }
        fun Element.androidName(): String = getAttributeNS(ANDROID_NS, "name")
        fun Element.toolsNode(): String = getAttributeNS(TOOLS_NS, "node")

        val mainPermissions = elements(mainDoc, "uses-permission").map { it.androidName() }.toSet()
        val playRemovedPermissions = elements(playDoc, "uses-permission")
            .filter { it.toolsNode() == "remove" }
            .map { it.androidName() }
            .toSet()

        val expectedRemovedPermissions = setOf(
            "android.permission.INTERNET",
            "android.permission.REQUEST_INSTALL_PACKAGES",
            "android.permission.WRITE_SECURE_SETTINGS",
            "android.permission.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS",
            "android.permission.FOREGROUND_SERVICE",
            "android.permission.FOREGROUND_SERVICE_SPECIAL_USE",
        )
        for (permission in expectedRemovedPermissions) {
            assertTrue("permissão $permission não existe no manifesto principal", permission in mainPermissions)
            assertTrue(
                """src/play/AndroidManifest.xml deve remover $permission com tools:node="remove"""",
                permission in playRemovedPermissions,
            )
        }
        assertEquals("src/play/AndroidManifest.xml só deve remover as permissões proibidas", expectedRemovedPermissions, playRemovedPermissions)

        val mainServices = elements(mainDoc, "service").map { it.androidName() }.toSet()
        val playServiceElements = elements(playDoc, "service")
        for (element in playServiceElements) {
            assertEquals("application", (element.parentNode as? Element)?.tagName)
        }
        val playRemovedServices = playServiceElements
            .filter { it.toolsNode() == "remove" }
            .map { it.androidName() }
            .toSet()
        val expectedRemovedServices = setOf(".messaging.RoboLigadoService")
        for (service in expectedRemovedServices) {
            assertTrue("serviço $service não existe no manifesto principal", service in mainServices)
            assertTrue(
                """src/play/AndroidManifest.xml deve remover $service com tools:node="remove"""",
                service in playRemovedServices,
            )
        }
        assertEquals("src/play/AndroidManifest.xml só deve remover o serviço proibido", expectedRemovedServices, playRemovedServices)

        val mainReceivers = elements(mainDoc, "receiver").map { it.androidName() }.toSet()
        val playReceiverElements = elements(playDoc, "receiver")
        for (element in playReceiverElements) {
            assertEquals("application", (element.parentNode as? Element)?.tagName)
        }
        val playRemovedReceivers = playReceiverElements
            .filter { it.toolsNode() == "remove" }
            .map { it.androidName() }
            .toSet()
        val expectedRemovedReceivers = setOf(
            ".update.UpdateInstallReceiver",
            ".update.UpdateCheckReceiver",
        )
        for (receiver in expectedRemovedReceivers) {
            assertTrue("receiver $receiver não existe no manifesto principal", receiver in mainReceivers)
            assertTrue(
                """src/play/AndroidManifest.xml deve remover $receiver com tools:node="remove"""",
                receiver in playRemovedReceivers,
            )
        }
        assertEquals("src/play/AndroidManifest.xml só deve remover os receivers proibidos", expectedRemovedReceivers, playRemovedReceivers)

        val playText = playManifestFile.readText()
        for (essential in listOf(
            "POST_NOTIFICATIONS",
            "RECEIVE_BOOT_COMPLETED",
            "WAKE_LOCK",
            "MainActivity",
            "WhatsAppNotificationService",
            "ReturnToRobotReceiver",
            "RobotWatchdogReceiver",
        )) {
            assertFalse("src/play/AndroidManifest.xml não pode tocar em $essential", essential in playText)
        }
    }

    @Test fun `only the self-updater talks to the network, so the play build can drop INTERNET`() {
        // A versão Play tira a permissão INTERNET (src/play/AndroidManifest.xml). Qualquer rede fora do pacote
        // update/ (que fica desligado na Play) quebraria lá com SecurityException.
        val network = Regex("""\b(?:HttpURLConnection|HttpsURLConnection|URLConnection|java\.net\.URL|openConnection|okhttp3|WebView)\b|\bURL\(|\bSocket\(""")
        val offenders = sources
            .filterNot { it.invariantSeparatorsPath.contains("/com/barberflow/app/update/") }
            .filter { network.containsMatchIn(it.readText()) }
            .map { it.name }
        assertEquals("só o pacote update/ pode usar rede", emptyList<String>(), offenders)
    }

    @Test fun `compiled distribution flags are mutually consistent`() {
        val expectedApkFeatures = !BuildConfig.PLAY_DISTRIBUTION
        assertEquals(expectedApkFeatures, BuildConfig.KEEP_ALIVE_FGS)
        assertEquals(expectedApkFeatures, BuildConfig.SELF_UPDATE_ENABLED)
        assertEquals(expectedApkFeatures, BuildConfig.DIRECT_BATTERY_EXEMPTION)
    }

    @Test fun `only KeepAlive and the service itself know the foreground service exists`() {
        assertTrue(sources.size > 50)
        val allowed = setOf("KeepAlive.kt", "RoboLigadoService.kt")
        val offenders = sources
            .filter { file -> file.name !in allowed }
            .filter { file -> file.readText().let { "RoboLigadoService" in it || "startForegroundService" in it } }
            .map { it.name }
        assertEquals("nenhum outro código pode depender do serviço", emptyList<String>(), offenders)
    }

    @Test fun `the build flag is only read inside KeepAlive`() {
        val flagReaders = sources.filter { "KEEP_ALIVE_FGS" in it.readText() }.map { it.name }
        assertEquals(listOf("KeepAlive.kt"), flagReaders)
    }

    @Test fun `manifest asks to read contacts and never to write them`() {
        val principal = """<uses-permission android:name="android.permission.READ_CONTACTS"/>"""
        assertEquals("READ_CONTACTS declarada uma vez só", 1, Regex(Regex.escape(principal)).findAll(manifest).count())
        // Nenhuma outra permissão de contatos, em nenhum manifesto do módulo: escrever contato nunca é necessário.
        val manifestos = File(moduleDir, "src").walkTopDown().filter { it.name == "AndroidManifest.xml" }.toList()
        assertTrue(manifestos.size >= 2)
        val permissoesDeContatos = manifestos
            .flatMap { Regex("""android\.permission\.\w*CONTACTS\w*""").findAll(it.readText()).map { m -> m.value }.toList() }
            .toSet()
        assertEquals("só a leitura dos contatos", setOf("android.permission.READ_CONTACTS"), permissoesDeContatos)
        assertFalse(manifest.contains("WRITE_CONTACTS"))
        // O app da Play também lê contatos: o overlay da Play não pode removê-la.
        val play = File(moduleDir, "src/play/AndroidManifest.xml").readText()
        assertFalse("a variante play NÃO remove READ_CONTACTS", play.contains("CONTACTS"))
    }

    @Test fun `manifest disables cloud backup and device-to-device transfer`() {
        assertTrue(manifest.contains("""android:allowBackup="false""""))
        assertTrue(manifest.contains("""android:dataExtractionRules="@xml/data_extraction_rules""""))
        val rulesFile = File(moduleDir, "src/main/res/xml/data_extraction_rules.xml")
        assertTrue("falta res/xml/data_extraction_rules.xml", rulesFile.isFile)

        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(rulesFile)
        fun hasRootExclude(sectionTag: String): Boolean {
            val section = doc.getElementsByTagName(sectionTag).item(0) as? Element ?: return false
            val excludes = section.getElementsByTagName("exclude")
            return (0 until excludes.length).any { idx ->
                val el = excludes.item(idx) as Element
                el.getAttribute("domain") == "root" && el.getAttribute("path") == "."
            }
        }
        assertTrue("cloud-backup deve excluir domain=root path=.", hasRootExclude("cloud-backup"))
        assertTrue("device-transfer deve excluir domain=root path=.", hasRootExclude("device-transfer"))
    }

    @Test fun `strings xml defines Adega Flow app and notification listener labels`() {
        val stringsFile = File(moduleDir, "src/main/res/values/strings.xml")
        assertTrue("falta android-app/src/main/res/values/strings.xml", stringsFile.isFile)
        val factory = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
        val doc = factory.newDocumentBuilder().parse(stringsFile)
        val stringNodes = doc.getElementsByTagName("string")
        val stringElements = (0 until stringNodes.length).map { stringNodes.item(it) as Element }
        val names = stringElements.map { it.getAttribute("name") }
        assertEquals("nomes duplicados em strings.xml", names.size, names.toSet().size)
        val strings = stringElements.associate { it.getAttribute("name") to it.textContent }
        assertEquals("Adega Flow", strings["app_name"])
        assertEquals("Adega Flow — mensagens", strings["notification_listener_label"])
    }

    @Test fun `styles xml and values v31 use Adega Flow theme colors and splash screen background`() {
        val factory = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }

        fun themeItems(file: File): Map<String, Element> {
            assertTrue("falta ${file.path}", file.isFile)
            val doc = factory.newDocumentBuilder().parse(file)
            val styles = doc.getElementsByTagName("style")
            val theme = (0 until styles.length)
                .map { styles.item(it) as Element }
                .firstOrNull { it.getAttribute("name") == "Theme.BarberFlow" }
                ?: error("Theme.BarberFlow não está em ${file.path}")
            assertEquals("android:style/Theme.Material.Light.NoActionBar", theme.getAttribute("parent"))
            val itemNodes = theme.getElementsByTagName("item")
            return (0 until itemNodes.length)
                .map { itemNodes.item(it) as Element }
                .associateBy { it.getAttribute("name") }
        }

        val baseItems = themeItems(File(moduleDir, "src/main/res/values/styles.xml"))
        assertEquals("sans", baseItems.getValue("android:fontFamily").textContent.trim())
        assertEquals("#8E2A3B", baseItems.getValue("android:colorAccent").textContent.trim())
        assertEquals("#F7F5F1", baseItems.getValue("android:windowBackground").textContent.trim())
        val forceDark = baseItems.getValue("android:forceDarkAllowed")
        assertEquals("false", forceDark.textContent.trim())
        assertEquals("29", forceDark.getAttributeNS(TOOLS_NS, "targetApi"))

        val v31Items = themeItems(File(moduleDir, "src/main/res/values-v31/styles.xml"))
        assertEquals("sans", v31Items.getValue("android:fontFamily").textContent.trim())
        assertEquals("#8E2A3B", v31Items.getValue("android:colorAccent").textContent.trim())
        assertEquals("#F7F5F1", v31Items.getValue("android:windowBackground").textContent.trim())
        assertEquals("false", v31Items.getValue("android:forceDarkAllowed").textContent.trim())
        assertEquals("#F7F5F1", v31Items.getValue("android:windowSplashScreenBackground").textContent.trim())
    }

    @Test fun `manifest references string labels disables fullBackupContent and disables predictive back`() {
        val factory = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
        val manifestDoc = factory.newDocumentBuilder().parse(File(moduleDir, "src/main/AndroidManifest.xml"))
        val app = manifestDoc.getElementsByTagName("application").item(0) as Element
        assertEquals("false", app.getAttributeNS(ANDROID_NS, "allowBackup"))
        assertEquals("false", app.getAttributeNS(ANDROID_NS, "fullBackupContent"))
        assertEquals("false", app.getAttributeNS(ANDROID_NS, "enableOnBackInvokedCallback"))
        assertEquals("@string/app_name", app.getAttributeNS(ANDROID_NS, "label"))
        assertEquals("@drawable/ic_adega_flow", app.getAttributeNS(ANDROID_NS, "icon"))
        val services = manifestDoc.getElementsByTagName("service")
        val listener = (0 until services.length)
            .map { services.item(it) as Element }
            .firstOrNull { it.getAttributeNS(ANDROID_NS, "name") == ".messaging.WhatsAppNotificationService" }
            ?: error("WhatsAppNotificationService não está no manifesto")
        assertEquals("@string/notification_listener_label", listener.getAttributeNS(ANDROID_NS, "label"))
    }

    companion object {
        private const val ANDROID_NS = "http://schemas.android.com/apk/res/android"
        private const val TOOLS_NS = "http://schemas.android.com/tools"
    }
}
