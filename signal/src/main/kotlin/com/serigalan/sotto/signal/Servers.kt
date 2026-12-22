// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.signal

import java.util.Base64
import org.signal.libsignal.protocol.ecc.ECPublicKey
import org.signal.libsignal.zkgroup.GenericServerPublicParams
import org.signal.libsignal.zkgroup.ServerPublicParams

/** Signal's servers, and the public keys by which what they sign is recognised. */
internal object Servers {
    const val STORAGE = "https://storage.signal.org"
    const val CALLS = "https://sfu.voip.signal.org"

    /** The server that keeps files, by the number a message gives for it. */
    fun files(number: Int): String? = when (number) {
        0 -> "https://cdn.signal.org"
        2 -> "https://cdn2.signal.org"
        3 -> "https://cdn3.signal.org"
        else -> null
    }

    /**
     * How the app introduces itself. The servers judge by the first part whether a client is too old; it names
     * the release of Signal's own app that was current when the libraries were last brought up to date.
     */
    fun userAgent(version: String) = "Signal-Android/8.39.5 Sotto/$version"

    /** Sign the certificates by which a sealed sender is known to the recipient. */
    val senderRoots: List<ECPublicKey> by lazy {
        listOf(
            "BXu6QIKVz5MA8gstzfOgRQGqyLqOwNKHL6INkv3IHWMF",
            "BUkY0I+9+oPgDCn4+Ac6Iu813yvqkDr/ga8DzLxFxuk6",
        ).map { ECPublicKey(Base64.getDecoder().decode(it)) }
    }

    val groups: ServerPublicParams by lazy {
        ServerPublicParams(Base64.getDecoder().decode(GROUPS))
    }

    val generic: GenericServerPublicParams by lazy {
        GenericServerPublicParams(Base64.getDecoder().decode(GENERIC))
    }

    val backups: GenericServerPublicParams by lazy {
        GenericServerPublicParams(Base64.getDecoder().decode(BACKUPS))
    }

    private const val GROUPS =
        "AMhf5ywVwITZMsff/eCyudZx9JDmkkkbV6PInzG4p8x3VqVJSFiMvnvlEKWuRob/1eaIetR31IYeAbm0NdOuHH8Qi+Rexi1wLlpzIo1g" +
        "stHWBfZzy1+qHRV5A4TqPp15YzBPm0WSggW6PbSn+F4lf57VCnHF7p8SvzAA2ZZJPYJURt8X7bbg+H3i+PEjH9DXItNEqs2sNcug37xZ" +
        "QDLm7X36nOoGPs54XsEGzPdEV+itQNGUFEjY6X9Uv+Acuks7NpyGvCoKxGwgKgE5XyJ+nNKlyHHOLb6N1NuHyBrZrgtY/JYJHRooo5CE" +
        "qYKBqdFnmbTVGEkCvJKxLnjwKWf+fEPoWeQFj5ObDjcKMZf2Jm2Ae69x+ikU5gBXsRmoF94GXTLfN0/vLt98KDPnxwAQL9j5V1jGOY8j" +
        "Ql6MLxEs56cwXN0dqCnImzVH3TZT1cJ8SW1BRX6qIVxEzjsSGx3yxF3suAilPMqGRp4ffyopjMD1JXiKR2RwLKzizUe5e8XyGOy9fplz" +
        "hw3jVzTRyUZTRSZKkMLWcQ/gv0E4aONNqs4P+NameAZYOD12qRkxosQQP5uux6B2nRyZ7sAV54DgFyLiRcq1FvwKw2EPQdk4HDoePrO/" +
        "RNUbyNddnM/mMgj4FW65xCoT1LmjrIjsv/Ggdlx46ueczhMgtBunx1/w8k8V+l8LVZ8gAT6wkU5J+DPQalQguMg12Jzug3q4TbdHiGCm" +
        "D9EunCwOmsLuLJkz6EcSYXtrlDEnAM+hicw7iergYLLlMXpfTdGxJCWJmP4zqUFeTTmsmhsjGBt7NiEB/9pFFEB3pSbf4iiUukw63Eo8" +
        "Aqnf4iwob6X1QviCWuc8t0LUlT9vALgh/f2DPVOOmR0RW6bgRvc7DSF20V/omg+YBw=="

    private const val GENERIC =
        "AeCO67P9mIv1yUHkdeZ9JF789GDbox61GvTqq3S4kYc1ADUWxWHQygU390tv1oRWt9WjkdZlU7mKkifF59ftjE+2ZlMmxns6I+ySiLpR" +
        "8FEmfu+TGpVp3zYTjNV93obJJTyBCCsSHVETCyQRbKdCyb5TMa6LGrvcZaX0Q/VAavhuNA/m4kSiRMgSnYrUjGhVekdDnF+7xioo4wvF" +
        "nxjIDh7uJQrYOWD6MloNGX7St5gbysTuQQ7i/HI38b9V8x8mKazuDSXxB//BKGZx/XHkK8cHX+QK1MPxYUVM1/CBI5oW"

    private const val BACKUPS =
        "AZwNSU55fsFCbgaxGRD11wO1juAs8Yr5GF8FPlGzzvdJJIKH5/4CC7ZJSOe3yL2vturVaRU2Cx0n751Vt8wkj1Y4pyiScu0/S10n647i" +
        "po+iq97JZQv+UOlwH8ThyNlGT5DfxXCwTqivxHuXvZpuezPgHk5Gxl5aC6xuNxOnwmFlmu4CeSgdhW8+Pp0vAJOQ1MsU2D0+/kzI+tU9" +
        "4nB3tybY/Ao1AcGW2q41uKQbnOJUWwmQaFT6s+xTISgzsg7CPox6oORGX8rnyk/9lic3DbGsUHctIVpMAl/ogJBb4aYC"
}
