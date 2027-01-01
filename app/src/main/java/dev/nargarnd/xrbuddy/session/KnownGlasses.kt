package dev.nargarnd.xrbuddy.session

/**
 * Glasses recognised by the display's product name (from its EDID), so they start a session without
 * asking. Only the VITURE Beast is verified; the other names come from public information and may
 * need fixing once someone reports what their glasses actually announce ("Copy device report").
 * The selector checks the model and control interface before enabling XREAL controls.
 */
object KnownGlasses {

    data class Model(
        val brand: String,
        /** Substrings of the display's product name, any case. */
        val names: List<String>,
        /** VITURE glasses are also controlled through their SDK. */
        val vitureSdk: Boolean = false,
        /** A 3840-wide output from these glasses is side-by-side 3D (else ultrawide). */
        val wideIsSbs: Boolean = true,
    )

    const val VITURE = "VITURE"
    const val XREAL = "XREAL"

    val models = listOf(
        Model(VITURE, listOf("VITURE"), vitureSdk = true),
        Model(XREAL, listOf("XREAL", "Nreal")),
        Model("RayNeo", listOf("RayNeo", "NXTWEAR")),
        Model("Rokid", listOf("Rokid")),
        Model("INMO", listOf("INMO Air")),
    )

    fun match(productName: String): Model? =
        productName.takeIf { it.isNotBlank() }?.let { name -> models.firstOrNull { m -> m.names.any { name.contains(it, ignoreCase = true) } } }
}
