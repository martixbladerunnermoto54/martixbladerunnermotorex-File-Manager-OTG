package com.example.data.usb

import java.util.Locale

/**
 * Distinct USB device roles so Mass Storage (MSC/BOT/UAS), Card Readers, MTP, PTP,
 * and Hubs are classified accurately and MTP/PTP devices are NEVER treated as raw block storage.
 */
enum class UsbDeviceRole(
    val label: String,
    val isBlockStorageCapable: Boolean
) {
    MASS_STORAGE_BOT("USB Mass Storage (MSC / BOT)", isBlockStorageCapable = true),
    MASS_STORAGE_UAS("USB Attached SCSI (MSC / UAS)", isBlockStorageCapable = true),
    CARD_READER("USB Card Reader (MSC)", isBlockStorageCapable = true),
    MASS_STORAGE_GENERIC("USB Mass Storage (MSC)", isBlockStorageCapable = true),
    MTP_DEVICE("MTP Media Device", isBlockStorageCapable = false),
    PTP_CAMERA("PTP Camera / Still Image", isBlockStorageCapable = false),
    USB_HUB("USB Hub", isBlockStorageCapable = false),
    HID_INPUT("HID Input Device", isBlockStorageCapable = false),
    CDC_SERIAL("USB Serial / Modem", isBlockStorageCapable = false),
    OTHER("USB Peripheral", isBlockStorageCapable = false)
}

/**
 * Pure-Kotlin snapshot of a USB interface descriptor for deterministic classification and JVM testing.
 */
data class UsbInterfaceDescriptorSnapshot(
    val interfaceClass: Int,
    val interfaceSubclass: Int,
    val interfaceProtocol: Int,
    val interfaceName: String? = null,
    val bulkInCount: Int = 0,
    val bulkOutCount: Int = 0,
    val maxPacketSizeBytes: Int = 0
)

data class UsbTransportClassification(
    val role: UsbDeviceRole,
    val isMassStorage: Boolean,
    val isScsiTransparent: Boolean,
    val isBulkOnlyTransport: Boolean,
    val isUas: Boolean,
    val isCardReader: Boolean,
    val isMtp: Boolean,
    val isPtp: Boolean,
    val isHub: Boolean,
    val interfaceSummary: String,
    val complianceTag: String,
    val advisoryNote: String
)

/**
 * Pure-Kotlin USB Transport & Device Role Classifier.
 * Strictly separates USB Mass Storage (Class 0x08) from MTP, PTP (Class 0x06), Hubs (Class 0x09),
 * and non-storage peripherals.
 */
object UsbDeviceClassifier {
    const val USB_CLASS_COMM = 0x02
    const val USB_CLASS_HID = 0x03
    const val USB_CLASS_STILL_IMAGE = 0x06
    const val USB_CLASS_MASS_STORAGE = 0x08
    const val USB_CLASS_HUB = 0x09
    const val USB_CLASS_CDC_DATA = 0x0A
    const val USB_CLASS_VENDOR_SPEC = 0xFF

    const val SUBCLASS_SCSI_TRANSPARENT = 0x06
    const val PROTOCOL_BULK_ONLY_TRANSPORT = 0x50
    const val PROTOCOL_UAS = 0x62

    const val SUBCLASS_STILL_IMAGE = 0x01
    const val PROTOCOL_PTP_MTP = 0x01

    private val cardReaderKeywords = listOf(
        "card reader", "sd/mmc", "sdhc", "sdxc", "microsd", "transflash", "tf reader", "multicard", "cardreader"
    )
    private val mtpKeywords = listOf("mtp", "media transfer", "android", "pixel", "galaxy", "xiaomi", "oneplus", "walkman")

    fun classify(
        deviceClass: Int,
        deviceSubclass: Int,
        deviceProtocol: Int,
        productName: String,
        manufacturerName: String,
        interfaces: List<UsbInterfaceDescriptorSnapshot>
    ): UsbTransportClassification {
        var hasMsc = deviceClass == USB_CLASS_MASS_STORAGE
        var isScsi = false
        var isBot = false
        var isUas = false
        var hasHub = deviceClass == USB_CLASS_HUB
        var hasStillImage = deviceClass == USB_CLASS_STILL_IMAGE
        var hasHid = deviceClass == USB_CLASS_HID
        var hasCdc = deviceClass == USB_CLASS_COMM || deviceClass == USB_CLASS_CDC_DATA
        var hasVendorMtpHint = false

        val classes = LinkedHashSet<String>()
        val combinedNameLower = "${productName.lowercase(Locale.US)} ${manufacturerName.lowercase(Locale.US)}"

        for (iface in interfaces) {
            val ifaceNameLower = iface.interfaceName?.lowercase(Locale.US).orEmpty()
            when (iface.interfaceClass) {
                USB_CLASS_MASS_STORAGE -> {
                    hasMsc = true
                    if (iface.interfaceSubclass == SUBCLASS_SCSI_TRANSPARENT) isScsi = true
                    if (iface.interfaceProtocol == PROTOCOL_BULK_ONLY_TRANSPORT) isBot = true
                    if (iface.interfaceProtocol == PROTOCOL_UAS) isUas = true
                    classes.add("Mass Storage (MSC)")
                }

                USB_CLASS_STILL_IMAGE -> {
                    hasStillImage = true
                    if (ifaceNameLower.contains("mtp")) {
                        hasVendorMtpHint = true
                        classes.add("MTP")
                    } else {
                        classes.add("PTP / Still Image")
                    }
                }

                USB_CLASS_HUB -> {
                    hasHub = true
                    classes.add("USB Hub")
                }

                USB_CLASS_HID -> {
                    hasHid = true
                    classes.add("HID")
                }

                USB_CLASS_COMM, USB_CLASS_CDC_DATA -> {
                    hasCdc = true
                    classes.add("CDC / Serial")
                }

                USB_CLASS_VENDOR_SPEC -> {
                    if (ifaceNameLower.contains("mtp") ||
                        (iface.interfaceSubclass == 0xFF && iface.interfaceProtocol == 0x00 &&
                            mtpKeywords.any { combinedNameLower.contains(it) })
                    ) {
                        hasVendorMtpHint = true
                        classes.add("MTP (Vendor)")
                    } else {
                        classes.add("Vendor 0xFF")
                    }
                }

                else -> {
                    classes.add(String.format(Locale.US, "Class 0x%02X", iface.interfaceClass))
                }
            }
        }

        val isCardReader = hasMsc && (
            cardReaderKeywords.any { combinedNameLower.contains(it) } ||
                interfaces.any { it.interfaceName?.lowercase(Locale.US)?.let { n -> cardReaderKeywords.any(n::contains) } == true }
            )

        val isMtp = !hasMsc && (
            hasVendorMtpHint ||
                (hasStillImage && mtpKeywords.any { combinedNameLower.contains(it) })
            )
        val isPtp = !hasMsc && !isMtp && hasStillImage

        val role = when {
            isCardReader -> UsbDeviceRole.CARD_READER
            hasMsc && isUas -> UsbDeviceRole.MASS_STORAGE_UAS
            hasMsc && isScsi && isBot -> UsbDeviceRole.MASS_STORAGE_BOT
            hasMsc -> UsbDeviceRole.MASS_STORAGE_GENERIC
            isMtp -> UsbDeviceRole.MTP_DEVICE
            isPtp -> UsbDeviceRole.PTP_CAMERA
            hasHub -> UsbDeviceRole.USB_HUB
            hasHid -> UsbDeviceRole.HID_INPUT
            hasCdc -> UsbDeviceRole.CDC_SERIAL
            else -> UsbDeviceRole.OTHER
        }

        val complianceTag = when (role) {
            UsbDeviceRole.CARD_READER -> if (isBot) "Card Reader • MSC / BOT" else "Card Reader • MSC"
            UsbDeviceRole.MASS_STORAGE_UAS -> "MSC • SCSI (0x06) • UAS (0x62)"
            UsbDeviceRole.MASS_STORAGE_BOT -> "MSC • SCSI (0x06) • BOT (0x50)"
            UsbDeviceRole.MASS_STORAGE_GENERIC -> "USB Mass Storage (MSC)"
            UsbDeviceRole.MTP_DEVICE -> "MTP Media Transfer (Non-Block)"
            UsbDeviceRole.PTP_CAMERA -> "PTP Still Image / Camera (Non-Block)"
            UsbDeviceRole.USB_HUB -> "USB Hub"
            UsbDeviceRole.HID_INPUT -> "HID Input Peripheral"
            UsbDeviceRole.CDC_SERIAL -> "CDC / USB Serial"
            UsbDeviceRole.OTHER -> classes.joinToString(" • ").ifEmpty { "USB Peripheral" }
        }

        val advisoryNote = when (role) {
            UsbDeviceRole.CARD_READER ->
                "USB Card Reader detected. Insert an SD/MicroSD card and tap Mount / Open OTG Drive (SAF) to browse."
            UsbDeviceRole.MASS_STORAGE_UAS,
            UsbDeviceRole.MASS_STORAGE_BOT,
            UsbDeviceRole.MASS_STORAGE_GENERIC ->
                "Standard USB Mass Storage drive ready. Mount via Android SAF to browse OS-supported filesystems (FAT32/exFAT/NTFS)."
            UsbDeviceRole.MTP_DEVICE ->
                "MTP device detected. MTP is a media-object protocol, not raw block storage; browse via Android's document picker if the OS exposes it."
            UsbDeviceRole.PTP_CAMERA ->
                "PTP camera detected. Cameras use Picture Transfer Protocol rather than USB Mass Storage block mounting."
            UsbDeviceRole.USB_HUB ->
                "USB Hub detected. Attach a USB flash drive or SD card reader to a downstream port on the hub."
            UsbDeviceRole.HID_INPUT,
            UsbDeviceRole.CDC_SERIAL,
            UsbDeviceRole.OTHER ->
                "Non-storage USB peripheral detected on host bus."
        }

        return UsbTransportClassification(
            role = role,
            isMassStorage = hasMsc,
            isScsiTransparent = isScsi,
            isBulkOnlyTransport = isBot,
            isUas = isUas,
            isCardReader = isCardReader,
            isMtp = isMtp,
            isPtp = isPtp,
            isHub = hasHub,
            interfaceSummary = classes.joinToString(" • ").ifEmpty { role.label },
            complianceTag = complianceTag,
            advisoryNote = advisoryNote
        )
    }
}
