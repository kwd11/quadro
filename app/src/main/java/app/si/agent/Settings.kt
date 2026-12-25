package app.si.agent

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import kotlinx.coroutines.flow.MutableStateFlow
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Where answers come from. The ones with a [base] speak the OpenAI chat format, so one client serves them all;
 * [keys] is the page where a key is made.
 */
enum class Provider(val label: String, val base: String = "", val keys: String = "") {
    CLAUDE("Claude Code"), GEMINI("Gemini"), OPENAI("OpenAI"), CUSTOM("Ollama"),
    OPENROUTER("OpenRouter", "https://openrouter.ai/api/v1", "https://openrouter.ai/keys"),
    ANTHROPIC("Claude API", "https://api.anthropic.com/v1", "https://platform.claude.com/settings/keys"),
    GROQ("Groq", "https://api.groq.com/openai/v1", "https://console.groq.com/keys"),
    MISTRAL("Mistral", "https://api.mistral.ai/v1", "https://console.mistral.ai/api-keys"),
    DEEPSEEK("DeepSeek", "https://api.deepseek.com", "https://platform.deepseek.com/api_keys"),
    XAI("xAI", "https://api.x.ai/v1", "https://console.x.ai");

    companion object {
        /** A build made with -PmoreProviders=false shows only the first four. */
        val shown get() = entries.filter { it.base.isEmpty() || BuildConfig.MORE_PROVIDERS }
    }
}
enum class Ears(val label: String) { PHONE("Phone"), CLOUD("Cloud"), LIVE("Gemini Live"), FLOW("Wispr Flow") }
enum class Voice(val label: String) { NATURAL("Natural"), ANDROID("Android"), GEMINI("Gemini"), OPENAI("OpenAI"), ELEVEN("ElevenLabs"), AZURE("Azure Neural"), OFF("Silent") }
enum class Theme(val label: String) { PEARL("Pearl"), CYAN("Cyan"), GOLD("Gold"), VIOLET("Violet"), CRIMSON("Crimson") }

/** How often Quadro stops for a permission card. What Safety blocks outright stays blocked in all of them. */
enum class Asking(val label: String) { ALL("Every new thing"), RISKY("Only risky"), NEVER("Never") }

/** How long a pause may last before Quadro takes it as the end. */
enum class Pauses(val label: String, val calm: Float) { QUICK("Quick", .65f), NORMAL("Normal", 1f), PATIENT("Patient", 1.7f) }

data class Config(
    val provider: Provider = Provider.CLAUDE,
    val claudeModel: String = "sonnet",
    val geminiModel: String = "gemini-3.8-flash",
    val liveModel: String = "gemini-3.8-live",
    val geminiTtsModel: String = "gemini-3.8-flash-tts",
    val geminiVoice: String = "Kore",
    val openaiModel: String = "gpt-5.6-sol",
    val openaiTtsModel: String = "gpt-4o-mini-tts",
    val openaiSttModel: String = "gpt-transcribe",
    val customUrl: String = "http://192.168.1.10:11434/v1",
    val customModel: String = "qwen3",
    val ears: Ears = Ears.PHONE,
    val voice: Voice = Voice.ANDROID,
    val elevenVoice: String = "JBFqnCBsd6RMkjVDRZzb",
    val azureRegion: String = "westeurope",
    val azureVoice: String = "en-US-AvaMultilingualNeural",
    val naturalVoice: String = "F1",
    val language: String = "en-US",
    val theme: Theme = Theme.PEARL,
    val glass: String = "Obsidian",
    val bubble: Boolean = true,
    val useRoot: Boolean = true,
    val handsFree: Boolean = true,
    val maxSteps: Int = 40,
    val asking: Asking = Asking.RISKY,
    /** The model picked for each provider that has a list to pick from. */
    val models: Map<Provider, String> = emptyMap(),
    val pauses: Pauses = Pauses.NORMAL,
)

class Settings(private val ctx: Context) {
    private val prefs = ctx.getSharedPreferences("si", Context.MODE_PRIVATE)
    /** Wispr Flow has no API for other apps, but it types into any text field, Quadro's included. */
    val hasFlow get() = runCatching { ctx.packageManager.getPackageInfo(FLOW, 0) }.isSuccess

    init { if (!prefs.contains("flowOffered") && hasFlow) prefs.edit().putBoolean("flowOffered", true).putString("ears", Ears.FLOW.name).apply() }
    val config = MutableStateFlow(load())

    private inline fun <reified E : Enum<E>> e(key: String, d: E): E = prefs.getString(key, null)?.let { n -> enumValues<E>().find { it.name == n } } ?: d
    private fun s(key: String, d: String) = prefs.getString(key, null)?.takeIf { it.isNotBlank() } ?: d

    private fun load() = Config().let { d ->
        Config(
            // Without a key Gemini can't answer, so an earlier default falls back to Claude Code.
            e("provider", d.provider).let { if (it == Provider.GEMINI && !prefs.contains("k_gemini")) Provider.CLAUDE else it }, s("claudeModel", d.claudeModel), s("geminiModel", d.geminiModel), s("liveModel", d.liveModel), s("geminiTtsModel", d.geminiTtsModel), s("geminiVoice", d.geminiVoice),
            s("openaiModel", d.openaiModel), s("openaiTtsModel", d.openaiTtsModel), s("openaiSttModel", d.openaiSttModel), s("customUrl", d.customUrl), s("customModel", d.customModel),
            e("ears", d.ears), e("voice", d.voice), s("elevenVoice", d.elevenVoice), s("azureRegion", d.azureRegion), s("azureVoice", d.azureVoice), s("naturalVoice", d.naturalVoice), s("language", d.language),
            e("theme", d.theme), s("glass", d.glass), prefs.getBoolean("bubbleOn", d.bubble), prefs.getBoolean("useRoot", d.useRoot), prefs.getBoolean("handsFree", d.handsFree), prefs.getInt("maxSteps", d.maxSteps), asking = e("asking", d.asking), pauses = e("pauses", d.pauses), models = Provider.entries.mapNotNull { p -> prefs.getString("model_${p.name}", null)?.takeIf { it.isNotBlank() }?.let { p to it } }.toMap(),
        )
    }

    fun update(f: (Config) -> Config) {
        val c = f(config.value)
        prefs.edit().apply {
            c.models.forEach { (p, m) -> putString("model_${p.name}", m) }
            putString("provider", c.provider.name); putString("geminiModel", c.geminiModel); putString("liveModel", c.liveModel); putString("geminiTtsModel", c.geminiTtsModel)
            putString("geminiVoice", c.geminiVoice); putString("openaiModel", c.openaiModel); putString("openaiTtsModel", c.openaiTtsModel); putString("openaiSttModel", c.openaiSttModel)
            putString("customUrl", c.customUrl); putString("customModel", c.customModel); putString("ears", c.ears.name); putString("voice", c.voice.name)
            putString("elevenVoice", c.elevenVoice); putString("azureRegion", c.azureRegion); putString("azureVoice", c.azureVoice); putString("language", c.language)
            putString("theme", c.theme.name); putString("glass", c.glass); putBoolean("bubbleOn", c.bubble); putBoolean("useRoot", c.useRoot); putBoolean("handsFree", c.handsFree); putInt("maxSteps", c.maxSteps); putString("asking", c.asking.name); putString("pauses", c.pauses.name); putString("claudeModel", c.claudeModel); putString("naturalVoice", c.naturalVoice)
        }.apply()
        config.value = c
    }

    // API keys are encrypted with a key that never leaves the Android Keystore.
    private fun master(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey("si", null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder("si", KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }

    fun setSecret(name: String, value: String) {
        if (value.isBlank()) { prefs.edit().remove("k_$name").apply(); return }
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, master()) }
        prefs.edit().putString("k_$name", Base64.encodeToString(c.iv + c.doFinal(value.trim().toByteArray()), Base64.NO_WRAP)).apply()
    }

    fun secret(name: String): String = runCatching {
        val b = Base64.decode(prefs.getString("k_$name", null) ?: return "", Base64.NO_WRAP)
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, master(), GCMParameterSpec(128, b, 0, 12)) }
        String(c.doFinal(b, 12, b.size - 12))
    }.getOrDefault("")

    /** What can really be used with the keys at hand, so picking Gemini Live without a key still listens. */
    fun ears(c: Config = config.value) = when {
        c.ears == Ears.FLOW && !hasFlow -> Ears.PHONE
        c.ears == Ears.LIVE && !hasSecret("gemini") -> Ears.PHONE
        c.ears == Ears.CLOUD && !hasSecret("gemini") && !(c.provider == Provider.OPENAI && hasSecret("openai")) -> Ears.PHONE
        else -> c.ears
    }
    val neural = app.si.agent.voice.NeuralVoice(java.io.File(ctx.noBackupFilesDir, "voice"))

    fun voice(c: Config = config.value) = when (c.voice) {
        Voice.NATURAL -> if (neural.state.value.ready) c.voice else Voice.ANDROID
        Voice.GEMINI -> if (hasSecret("gemini")) c.voice else Voice.ANDROID; Voice.OPENAI -> if (hasSecret("openai")) c.voice else Voice.ANDROID
        Voice.ELEVEN -> if (hasSecret("eleven")) c.voice else Voice.ANDROID; Voice.AZURE -> if (hasSecret("azure")) c.voice else Voice.ANDROID; else -> c.voice
    }

    companion object { const val FLOW = "com.wispr.flowapp" }

    fun hasSecret(name: String) = prefs.contains("k_$name")
}
