package app.aaps.pump.omnipod.common.ui

object O5CredentialStores {

    const val KEY_MANAGER_ORIGIN = "https://api.osaid-keymanager.org"
    const val KEY_MANAGER_START_URL = "$KEY_MANAGER_ORIGIN/o5/aaps/start"
    const val TOKEN_CLAIM_URL = "https://o5-credential-server.captcg-o5-8842.workers.dev/claim"

    internal fun acceptsKeyManagerMessage(origin: String, isMainFrame: Boolean): Boolean =
        isMainFrame && origin == KEY_MANAGER_ORIGIN
}
