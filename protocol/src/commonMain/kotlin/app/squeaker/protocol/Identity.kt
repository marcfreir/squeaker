package app.squeaker.protocol

/**
 * A Squeaker identity is just an Ed25519 public key. There is no account and no server
 * that "owns" you: whoever holds the matching secret key is you, on any hub, on any device.
 *
 * Text form: `sq1` + base32 of the 32-byte key (55 characters), e.g. `sq1qd7k…`.
 * The short handle (`@qd7k2m4x`) is only for display; the full id is what is verified.
 */
class SqueakId(bytes: ByteArray) : Comparable<SqueakId> {
    private val key: ByteArray = bytes.copyOf()

    init {
        require(key.size == Sodium.PUBLIC_KEY_BYTES) { "A Squeak id is a 32-byte Ed25519 public key" }
    }

    val publicKey: ByteArray get() = key.copyOf()

    val text: String by lazy { PREFIX + Base32.encode(key) }

    /** Display-only short handle. */
    val short: String get() = text.removePrefix(PREFIX).take(8)

    override fun equals(other: Any?) = other is SqueakId && key.contentEquals(other.key)
    override fun hashCode() = key.contentHashCode()
    override fun compareTo(other: SqueakId): Int {
        for (i in key.indices) {
            val d = (key[i].toInt() and 0xFF) - (other.key[i].toInt() and 0xFF)
            if (d != 0) return d
        }
        return 0
    }
    override fun toString() = text

    fun write(w: SqueakWriter) { w.raw(key) }

    companion object {
        const val PREFIX = "sq1"

        fun read(r: SqueakReader) = SqueakId(r.raw(Sodium.PUBLIC_KEY_BYTES))

        fun parse(text: String): SqueakId {
            val t = text.trim().removePrefix("@")
            if (!t.startsWith(PREFIX)) throw SqueakFormatException("Squeak ids start with '$PREFIX'")
            val raw = Base32.decode(t.removePrefix(PREFIX))
            if (raw.size != Sodium.PUBLIC_KEY_BYTES) throw SqueakFormatException("Wrong length for a Squeak id")
            return SqueakId(raw)
        }
    }
}

/**
 * The secret half. Created from a 32-byte seed, which is all that needs to be stored
 * (encrypted, in the device's SqueakDB) or written down as a backup.
 */
class SqueakKeys private constructor(private val seed: ByteArray) {
    private val publicKey: ByteArray
    private val secretKey: ByteArray

    init {
        val (pk, sk) = Sodium.signKeyPair(seed)
        publicKey = pk
        secretKey = sk
    }

    val id: SqueakId = SqueakId(publicKey)

    fun sign(message: ByteArray): ByteArray = Sodium.sign(secretKey, message)

    /** Opens a sealed box addressed to this identity. */
    fun unseal(sealed: ByteArray): ByteArray? = Sodium.unseal(publicKey, secretKey, sealed)

    /** Export for encrypted storage or a backup. Handle with care. */
    fun exportSeed(): ByteArray = seed.copyOf()

    fun wipe() {
        seed.fill(0)
        secretKey.fill(0)
    }

    companion object {
        fun generate(): SqueakKeys = SqueakKeys(Sodium.random(Sodium.SEED_BYTES))

        fun fromSeed(seed: ByteArray): SqueakKeys {
            require(seed.size == Sodium.SEED_BYTES) { "Seed must be 32 bytes" }
            return SqueakKeys(seed.copyOf())
        }
    }
}
