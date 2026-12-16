package dev.nargarnd.xrbuddy.space

/**
 * Which pair of glasses XR Space's stores keep values for (the stored space, the head tracker's
 * bias): the glasses' serial hash where the link reads one, so that two pairs of one model keep their
 * own (#103); else the model's name.
 */
object GlassesKey {
    fun of(snHash: String, marketName: String): String = snHash.ifEmpty { legacy(marketName) }

    /** The key before the serial was read without VITURE's SDK: the model's name. */
    fun legacy(marketName: String): String = marketName.ifEmpty { "glasses" }
}
