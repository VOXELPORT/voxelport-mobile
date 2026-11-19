package com.voxelport.android

/**
 * A custom address (yourname.voxelport.in) lives on the one relay that created it, so a tunnel that uses an address has to start
 * on that relay again. The region is remembered when the relay confirms the address.
 */
object NameRegion {
    private val VALID = setOf("in", "eu", "la")

    /** "auto" while there is no address; otherwise the region the address was claimed in (India for addresses made before regions were remembered). */
    fun forStart(claimName: String, savedRegion: String): String =
        if (claimName.isBlank()) "auto" else savedRegion.takeIf { it in VALID } ?: "in"

    /** What to remember when the relay confirms [name]: the region the tunnel is in now (or the old value if that is unknown); nothing once the address is gone. */
    fun toRemember(name: String, tunnelRegion: String, saved: String): String =
        if (name.isBlank()) "" else tunnelRegion.takeIf { it in VALID } ?: saved
}
