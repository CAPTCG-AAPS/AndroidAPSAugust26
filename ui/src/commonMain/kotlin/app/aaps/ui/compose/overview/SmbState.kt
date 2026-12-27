package app.aaps.ui.compose.overview

/**
 * What the overview shows about SMB: a small insulin triangle at the corner of the closed-loop icon in the
 * pill, see [OverviewPill]. SMB runs only in closed loop, so the other modes do not show it.
 */
enum class SmbState {

    /** SMB is switched off or the algorithm does not support it. */
    OFF,

    /** The latest loop run allowed SMB, even if it did not need a dose. */
    ON,

    /** The latest loop run did not allow SMB or there is no recent result. */
    BLOCKED
}
