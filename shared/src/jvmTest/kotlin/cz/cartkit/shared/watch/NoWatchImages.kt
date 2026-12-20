package cz.cartkit.shared.watch

import cz.cartkit.shared.flyer.FlyerImageFiles

/** Searching and watching only read text, so any access to an image fails the test. */
internal object NoWatchImages : FlyerImageFiles {
    override fun sizes() = emptyMap<String, Long>()
    override fun path(chain: String, url: String): String = error("image")
    override fun read(path: String): ByteArray? = error("image")
    override fun write(path: String, bytes: ByteArray): Unit = error("image")
    override fun remove(path: String): Unit = error("image")
}
