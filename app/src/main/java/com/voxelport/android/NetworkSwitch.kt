package com.voxelport.android

/**
 * Whether the phone moved to another network. The connection to the relay belongs to the network it was made on:
 * after a move it is dead, but takes a minute to say so, and a friend's wake-up sent into it is lost.
 */
class NetworkSwitch {
    private var current: Long? = null

    /** [id] is now the default network. True when that is a move away from an earlier one. */
    fun available(id: Long): Boolean {
        val moved = current != null && current != id
        current = id
        return moved
    }
}
