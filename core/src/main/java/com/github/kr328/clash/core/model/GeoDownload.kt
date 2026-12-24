package com.github.kr328.clash.core.model

import kotlinx.serialization.Serializable

/** A geodata database being downloaded. [total] is -1 when the source does not say. */
@Serializable
data class GeoDownload(
    val asset: String = "",
    val host: String = "",
    val received: Long = 0,
    val total: Long = -1,
)
