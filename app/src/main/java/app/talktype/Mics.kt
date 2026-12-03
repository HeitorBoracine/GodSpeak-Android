package app.talktype

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.util.Log

/**
 * Escolha do microfone, com volta automática para o do celular. A escolha é guardada como
 * "tipo|endereço|nome" ([keyOf]), e não pelo id do Android, que muda a cada vez que o aparelho
 * (por exemplo, um fone Bluetooth) conecta de novo.
 */
object Mics {
    private const val TAG = "GodSpeak"

    /** Microfone pedido para a gravação de agora: [device] null = o padrão do celular. [notice] é um aviso para mostrar. */
    class Route(val device: AudioDeviceInfo?, val notice: String?)

    private var engaged = false
    private var oldMode = AudioManager.MODE_NORMAL
    /** Já avisamos que o microfone escolhido está desconectado; só avisa de novo depois que ele reconectar. */
    private var notifiedMissing = false

    fun isBluetooth(d: AudioDeviceInfo): Boolean =
        d.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || (Build.VERSION.SDK_INT >= 31 && d.type == AudioDeviceInfo.TYPE_BLE_HEADSET)

    private fun supported(d: AudioDeviceInfo): Boolean {
        if (!d.isSource) return false
        return when (d.type) {
            AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET,
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> true
            else -> Build.VERSION.SDK_INT >= 31 && d.type == AudioDeviceInfo.TYPE_BLE_HEADSET
        }
    }

    /** Microfones externos conectados agora (o do próprio celular é sempre a opção "automático"). */
    fun list(ctx: Context): List<AudioDeviceInfo> =
        runCatching {
            ctx.getSystemService(AudioManager::class.java).getDevices(AudioManager.GET_DEVICES_INPUTS).filter(::supported)
        }.getOrDefault(emptyList())

    fun keyOf(d: AudioDeviceInfo) = "${d.type}|${d.address}|${d.productName}"

    fun nameOfKey(key: String) = key.split("|", limit = 3).getOrNull(2).orEmpty()

    fun label(d: AudioDeviceInfo): String {
        val kind = when {
            isBluetooth(d) -> "Bluetooth"
            d.type == AudioDeviceInfo.TYPE_USB_DEVICE || d.type == AudioDeviceInfo.TYPE_USB_HEADSET -> "USB"
            else -> tr("com fio", "wired")
        }
        val name = d.productName?.toString().orEmpty().ifBlank { kind }
        return if (name.contains(kind, ignoreCase = true)) name else "$name ($kind)"
    }

    /** O dispositivo conectado que corresponde à escolha guardada, ou null se não está conectado. */
    fun find(ctx: Context, key: String): AudioDeviceInfo? {
        if (key.isEmpty()) return null
        val all = list(ctx)
        all.firstOrNull { keyOf(it) == key }?.let { return it }
        // O endereço pode vir diferente de uma conexão para outra: aceita mesmo tipo e mesmo nome.
        val parts = key.split("|", limit = 3)
        if (parts.size < 3) return null
        return all.firstOrNull { it.type.toString() == parts[0] && it.productName?.toString() == parts[2] }
    }

    /**
     * Decide o microfone da gravação que vai começar. Se o escolhido não está conectado, sem
     * permissão ou não dá para ativar, devolve null (microfone do celular) e um aviso: o ditado
     * nunca fica sem som.
     */
    fun prepare(ctx: Context): Route {
        val choice = Prefs.micChoice
        if (choice.isEmpty()) return Route(null, null)
        val name = nameOfKey(choice).ifBlank { tr("escolhido", "selected") }
        val dev = find(ctx, choice)
        if (dev == null) {
            val notice = if (notifiedMissing) null
            else tr("Microfone \"$name\" não está conectado - usando o do celular", "Microphone \"$name\" is not connected - using the phone's")
            notifiedMissing = true
            return Route(null, notice)
        }
        notifiedMissing = false
        if (isBluetooth(dev) && Build.VERSION.SDK_INT >= 31 &&
            ctx.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED
        ) {
            return Route(null, tr("Falta a permissão de Bluetooth para usar \"$name\" - usando o microfone do celular", "Bluetooth permission is missing for \"$name\" - using the phone's microphone"))
        }
        if (!engage(ctx, dev)) {
            return Route(null, tr("Não consegui usar o microfone \"$name\" - usando o do celular", "Could not use microphone \"$name\" - using the phone's"))
        }
        return Route(dev, null)
    }

    /** Microfones Bluetooth só gravam depois de o Android abrir o canal de voz com o fone. */
    private fun engage(ctx: Context, dev: AudioDeviceInfo): Boolean {
        if (!isBluetooth(dev)) return true
        val am = ctx.getSystemService(AudioManager::class.java)
        return try {
            oldMode = am.mode
            am.mode = AudioManager.MODE_IN_COMMUNICATION
            val ok = if (Build.VERSION.SDK_INT >= 31) {
                val out = am.availableCommunicationDevices.firstOrNull { it.type == dev.type && it.address == dev.address }
                out != null && am.setCommunicationDevice(out)
            } else {
                @Suppress("DEPRECATION")
                run {
                    am.startBluetoothSco()
                    am.isBluetoothScoOn = true
                }
                true
            }
            engaged = ok
            if (!ok) am.mode = oldMode
            ok
        } catch (e: Exception) {
            Log.w(TAG, "microfone: não consegui ativar o Bluetooth: ${e.message}")
            runCatching { am.mode = oldMode }
            false
        }
    }

    /** Devolve o áudio do celular ao normal depois de gravar (desfaz o que [engage] fez). */
    fun release(ctx: Context) {
        if (!engaged) return
        engaged = false
        val am = ctx.getSystemService(AudioManager::class.java)
        runCatching {
            if (Build.VERSION.SDK_INT >= 31) {
                am.clearCommunicationDevice()
            } else {
                @Suppress("DEPRECATION")
                run {
                    am.stopBluetoothSco()
                    am.isBluetoothScoOn = false
                }
            }
            am.mode = oldMode
        }
    }
}
