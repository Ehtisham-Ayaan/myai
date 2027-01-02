package com.ehti.petpal

import android.app.DownloadManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Handler
import android.os.Looper
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.zip.GZIPInputStream

/** A TinyASR model for a few languages. [size] and [sha] are of the unpacked file. */
enum class SpeechPack(val file: String, val zipped: Long, val size: Long, val sha: String) {
    ENGLISH("en-ru-uk.tzf", 33_400_935L, 38_257_705L, "78ab8bfdf294829dcc804ec9403283bb9ce4e69483ea59812c49ea5934b7ee69"),
    URDU_HINDI("hi-mr-ur.tzf", 31_845_582L, 42_916_681L, "8b936c34c4aa1857425c016e5e304db87419129d3509835fd539ade5ddd4a133"),
    GU_BN_PA_SI_OR_AS("gu-bn-pa-si-or-as.tzf", 38_290_793L, 42_788_832L, "51e11a0bd0b8f4d5ca1f5fd30211fb9f5f06e9de6a19a7a14af079e7c96bbab1"),
    AR("ar.tzf", 31_288_180L, 47_732_701L, "9d7104277ee5cb5e6e2b66ad135ea1eea841ea43b1eb4108227e1ad47bcfaf41"),
    FA("fa.tzf", 35_815_690L, 40_114_515L, "a80a02ad9ebf8d07b44ab748f7117a76406dab060b4db24d919095e4aab18d8e"),
    NL_SV_NO_DA_IS_AF("nl-sv-no-da-is-af.tzf", 38_278_216L, 42_774_575L, "e1e95c3cee91f2c3f812ef772588260b91312858924b791976af831baa1604be"),
    RO_SQ("ro-sq.tzf", 36_809_390L, 41_175_750L, "4e87e1938a0ec5c6e709c9e8188cb206e70c85abaa02097ce4ea2d7e6da335bf"),
    AM("am.tzf", 36_730_123L, 41_182_851L, "a055c0c0e7b50a5ee20f1a7185f8da096138e3f6f863abac93cb2eae8f4b59e6"),
    KA_HY("ka-hy.tzf", 36_813_389L, 41_183_471L, "597b4283e5d0656afa6442e6e01d080370b4706e089fc518c429cc75a971d2df"),
    TR_AZ("tr-az.tzf", 31_313_496L, 37_020_527L, "7026d94521e77c9a85daa14a24a5b255cb27fce9455de2bb4d1c92a3ff2cd3e6"),
    TT_BA("tt-ba.tzf", 37_754_681L, 42_248_672L, "ec7282b816c9a8f2086b3ca97ee88a585f14b576c27fed3679b79039700b326c"),
    BE("be.tzf", 36_771_925L, 41_182_431L, "9a7deed4e0a6d5e9a6c700b4f50a450fccd0866c13aebea8cd6600aca3491e40"),
    BN("bn.tzf", 35_834_382L, 40_115_488L, "4ffebaba81f6b29ea4a17e36c7027469b582ef53bd813c640176db3418bb8d04"),
    BG_SR_HR_BS_SL_MK("bg-sr-hr-bs-sl-mk.tzf", 36_792_910L, 41_178_617L, "e368b3d48c6cf6d33f7b601eda3eed32c29240ac84ee03950daedcc41e4f9eb3"),
    MY("my.tzf", 35_838_550L, 40_117_529L, "98a6517d220300f8fe9ff2a40b54097a0157149f2efbdf3bc453377b4c65ea09"),
    YUE("yue.tzf", 39_728_127L, 44_359_429L, "a1976fee77ded43003a17bfd6c77645b264c79b3d09543e2bb07d26fa648132c"),
    ZH("zh.tzf", 37_248_428L, 49_852_403L, "77e634e6b16298862169df056b9f279dc9d4fd13f982eccc4f690c86a35e1bdd"),
    PL_CS_SK("pl-cs-sk.tzf", 31_813_763L, 39_697_123L, "85fe86f3c4dd21c290d8e564def1b3c0b45c92590a39f17baf3205d16189ca84"),
    HU_FI_ET("hu-fi-et.tzf", 37_774_766L, 42_240_304L, "0195c174615b8ebf537631b4d7e701afccb4267fbca371d0db6b58ab89790566"),
    FR_DE("fr-de.tzf", 32_274_593L, 37_013_290L, "18d414e8063fc51930fde88790432d1072043f8a23962c494371471d3cdbb4dc"),
    EL("el.tzf", 35_845_004L, 40_113_843L, "1812d4438bf59356ffc03658f2a6889b59a7dec00269f3735a0c7465e55c5c6a"),
    HE("he.tzf", 37_799_563L, 42_249_722L, "5e31c234cc34fa53237b0064ddf077f2d82379948b7897390817b63c9e6e02bf"),
    ID_MS("id-ms.tzf", 31_307_736L, 37_020_915L, "6cf71c6dff66da4e56b82cba4aa1b2042674cd3da3ba599e84e9fdf9b3533b3b"),
    EN_ES_IT_PT("en-es-it-pt.tzf", 32_201_841L, 36_923_569L, "93d31b5893148bc52012611ad0075fd84d1b51eee5b32bac8fca39fa1c8afdf3"),
    JA("ja.tzf", 38_764_152L, 43_302_166L, "a26b9d0a81371d26fd8bb53feff6488051496d9843da86a74f5838dc560b6da8"),
    TA_TE_KN_ML("ta-te-kn-ml.tzf", 38_749_394L, 43_324_246L, "f00f25e36f8c93b2fa5dc013551082da6084efc23154eab9f60aaf35500659e4"),
    KK_KY("kk-ky.tzf", 37_766_858L, 42_249_763L, "10a4794ec58ad81a25be9e41e15c06f7a0e8fb567091730cdf69309a50a094fd"),
    EN_KM("en-km.tzf", 30_127_841L, 34_618_350L, "5ab914b9d8e694ebfbb97483e732b0988ba2921baf4d36ce65f75182ca8d92d1"),
    KO("ko.tzf", 37_771_646L, 42_241_406L, "e35c44fd5da9f41daed7a7a2f18ef5cf3c00946a828de698258a28dce367dc4b"),
    KU("ku.tzf", 36_787_158L, 41_178_347L, "0c0a05fb7876b20ebe3abbe58ccddf56f2294561bd75ee175e4a8939f26d20ca"),
    TH_LO("th-lo.tzf", 36_804_870L, 41_183_271L, "2d80ed75a6ac3e7e7bf7a584f8ec3c879e82f100e5d0a5559147623e1764a42e"),
    LT_LV("lt-lv.tzf", 36_807_639L, 41_175_992L, "6b9cd898258b9e7eef85879e0b41a2af56e91ca6975aa5a570ef3e5f3b388148"),
    MN("mn.tzf", 36_715_471L, 41_184_009L, "499b413f1e53cedb90c535c62ed024622130e67bfe0762fcf4b8a075b583d32d"),
    TG("tg.tzf", 36_742_394L, 41_182_427L, "1b08f1e609a6d5f92e7f1e38ef9177318736edba49846278df07078a0ae0fd21"),
    TK("tk.tzf", 36_778_359L, 41_178_490L, "949368e54cf9627e7efb169359b4efbc371a05f72db30a0065d5cb939d579fac"),
    UZ("uz.tzf", 34_192_838L, 39_151_265L, "1d792a998e99f902e9fb5222efcbf9c0672bcd933f7b547f796dc5e29586058a"),
    VI("vi.tzf", 36_794_068L, 41_179_177L, "6c4f2ad58ad6444bae8c636c98d0ed6ef8305f266bac5769d948dcb366ade31f");

    val url get() = "https://huggingface.co/TelegramMessenger/TinyASR/resolve/0b8ad96c026b90e3d47e20fa2b3d7b0c87a68239/models/$file.gz"
    val megabytes get() = "${(zipped + 500_000) / 1_000_000} MB"

    companion object {
        /** [tag] is one of the [Language] tags, such as "ur-PK". */
        fun of(tag: String) = Language.of(tag).pack
    }
}

/** Downloads speech packs, checks that they arrived intact, and unpacks them. Main thread only. */
class SpeechPacks(private val app: Context, private val prefs: android.content.SharedPreferences) {
    enum class Step { MISSING, WAITING, DOWNLOADING, UNPACKING, FAILED, READY }
    class State(val step: Step, val percent: Int = 0)

    private val dm = app.getSystemService(DownloadManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private val unpacking = HashSet<SpeechPack>()
    private val failed = HashSet<SpeechPack>()

    fun fileOf(p: SpeechPack) = File(app.noBackupFilesDir, p.file)
    fun ready(p: SpeechPack) = fileOf(p).length() == p.size
    private fun zipOf(p: SpeechPack) = File(app.getExternalFilesDir(null) ?: app.filesDir, "${p.file}.gz.download")
    private fun key(p: SpeechPack) = "speech-${p.name}"
    private fun id(p: SpeechPack) = prefs.getLong(key(p), -1)
    private fun forget(p: SpeechPack) { id(p).let { if (it != -1L) dm.remove(it) }; prefs.edit().remove(key(p)).apply() }

    /** Unpacks a download as soon as it arrives, if the app is still running then. Otherwise [want] does it the next time. */
    fun watch() {
        app.registerReceiver(object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                val done = i.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -2)
                SpeechPack.entries.filter { id(it) == done }.forEach(::state)
            }
        }, IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE), Context.RECEIVER_EXPORTED) // it comes from Android's download app
    }

    /** Deletes a pack that nobody needs any more. */
    fun drop(p: SpeechPack) { if (p in unpacking) return; forget(p); failed -= p; zipOf(p).delete(); fileOf(p).delete() }

    /** Starts the download if it is needed. It waits for Wi-Fi unless [anyNetwork] is set. After a failure only [again] retries. */
    fun want(p: SpeechPack, anyNetwork: Boolean = false, again: Boolean = anyNetwork) {
        val s = state(p).step
        if (s == Step.READY || s == Step.UNPACKING || s == Step.DOWNLOADING) return
        if (s == Step.FAILED && !again || s == Step.WAITING && !anyNetwork) return
        forget(p); failed -= p; zipOf(p).delete()
        if (app.noBackupFilesDir.usableSpace < p.size + p.zipped + 50_000_000L) { failed += p; return }
        val id = dm.enqueue(DownloadManager.Request(Uri.parse(p.url))
            .setTitle("Orb: speech to text")
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE)
            .setAllowedOverMetered(anyNetwork)
            .setAllowedOverRoaming(false)
            .setDestinationInExternalFilesDir(app, null, zipOf(p).name))
        prefs.edit().putLong(key(p), id).apply()
    }

    /** Where the download is. Begins to unpack it when it has arrived. */
    fun state(p: SpeechPack): State {
        if (ready(p)) return State(Step.READY)
        if (p in unpacking) return State(Step.UNPACKING, 100)
        if (p in failed) return State(Step.FAILED)
        if (id(p) == -1L) return State(Step.MISSING)
        dm.query(DownloadManager.Query().setFilterById(id(p))).use { c ->
            if (!c.moveToFirst()) { forget(p); return State(Step.MISSING) }
            fun n(k: String) = c.getLong(c.getColumnIndexOrThrow(k))
            val percent = (n(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR) * 100 / p.zipped).toInt().coerceIn(0, 100)
            return when (n(DownloadManager.COLUMN_STATUS).toInt()) {
                DownloadManager.STATUS_SUCCESSFUL -> { unpack(p); State(Step.UNPACKING, 100) }
                DownloadManager.STATUS_FAILED -> { forget(p); failed += p; State(Step.FAILED) }
                DownloadManager.STATUS_RUNNING -> State(Step.DOWNLOADING, percent)
                else -> State(Step.WAITING, percent)
            }
        }
    }

    private fun unpack(p: SpeechPack) {
        unpacking += p
        worker.execute {
            val ok = install(zipOf(p), fileOf(p), p.size, p.sha)
            main.post { unpacking -= p; forget(p); if (!ok) failed += p }
        }
    }

    companion object {
        /** Unpacks [zip] to [to], and keeps it only when it is exactly the file that was tested. */
        internal fun install(zip: File, to: File, size: Long, sha: String): Boolean {
            val part = File(to.path + ".part")
            try {
                val md = MessageDigest.getInstance("SHA-256")
                var total = 0L
                GZIPInputStream(zip.inputStream().buffered()).use { from ->
                    part.outputStream().use { out ->
                        val b = ByteArray(1 shl 17)
                        while (total <= size) { val n = from.read(b); if (n < 0) break; md.update(b, 0, n); out.write(b, 0, n); total += n }
                    }
                }
                return total == size && md.digest().joinToString("") { "%02x".format(it) } == sha && part.renameTo(to)
            } catch (_: java.io.IOException) { return false } finally { part.delete() }
        }
    }
}
