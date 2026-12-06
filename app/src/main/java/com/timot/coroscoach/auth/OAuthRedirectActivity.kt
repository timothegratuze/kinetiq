package com.timot.coroscoach.auth

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import com.timot.coroscoach.MainActivity

/**
 * Cible du lien `<applicationId>://done` affiché par la page de retour loopback :
 * ramène l'app au premier plan une fois l'autorisation COROS terminée.
 */
class OAuthRedirectActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        startActivity(
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        )
        finish()
    }
}
