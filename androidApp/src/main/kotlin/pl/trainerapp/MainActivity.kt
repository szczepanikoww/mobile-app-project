package pl.trainerapp

import com.trainingapp.android.auth.CurrentActivity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.provider.CalendarContract
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.trainingapp.app.App
import com.trainingapp.feature.workoutlogging.rest.AndroidRestTimerNotifier
import pl.trainer.domain.ClientSession
import java.util.Locale
import pl.trainer.ui.LocalProviderPaymentSheet

class MainActivity : ComponentActivity() {
    /** Incremented when the rest-timer notification is tapped; the app then opens the live workout. */
    private var openWorkoutRequests by mutableIntStateOf(0)

    /** The code of an invite link (trainingapp://join/CODE) until the client shell has taken it. */
    private var inviteCode by mutableStateOf<String?>(null)

    /**
     * The UI language is English for now (team request), whatever the device locale. The Polish resources stay in
     * place: to follow the device again, remove this override.
     */
    override fun attachBaseContext(newBase: Context) {
        Locale.setDefault(UiLocale)
        val configuration = android.content.res.Configuration(newBase.resources.configuration).apply { setLocale(UiLocale) }
        super.attachBaseContext(newBase.createConfigurationContext(configuration))
    }
    /** Stripe's PaymentSheet for wallet payments; created before the activity starts, as Stripe requires. */
    private lateinit var paymentSheet: StripePaymentSheetHost

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Google sign-in shows its account picker over this activity.
        CurrentActivity.set(this)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT),
        )
        if (savedInstanceState == null) handleIntent(intent)
        paymentSheet = StripePaymentSheetHost(this)
        // The whole UI lives in :shared and :shared:app, so Android and desktop render the same shells.
        setContent {
            CompositionLocalProvider(LocalProviderPaymentSheet provides paymentSheet) {
                App(
                    openLiveWorkoutRequest = openWorkoutRequests,
                    addToCalendar = ::addToCalendar,
                    inviteCode = inviteCode,
                    onInviteCodeConsumed = { inviteCode = null },
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        CurrentActivity.set(this)
    }

    override fun onDestroy() {
        CurrentActivity.clear(this)
        super.onDestroy()
    }

    /**
     * "Dodaj do kalendarza" (G5, D6): the system calendar's insert screen, pre-filled. Only the time, the trainer and
     * the place are shared; no private notes, health data or chat content.
     */
    private fun addToCalendar(session: ClientSession) {
        val intent = Intent(Intent.ACTION_INSERT)
            .setData(CalendarContract.Events.CONTENT_URI)
            .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, session.session.start.toEpochMilliseconds())
            .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, session.session.end.toEpochMilliseconds())
            .putExtra(CalendarContract.Events.TITLE, getString(R.string.calendar_event_title, session.trainer.name))
            .putExtra(CalendarContract.Events.EVENT_LOCATION, session.session.location)
            .putExtra(CalendarContract.Events.EVENT_TIMEZONE, session.session.timeZone)
        try {
            startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            // No calendar app: nothing to open. The session stays in the app's own calendar.
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        if (intent?.getBooleanExtra(AndroidRestTimerNotifier.EXTRA_OPEN_WORKOUT, false) == true) {
            intent.removeExtra(AndroidRestTimerNotifier.EXTRA_OPEN_WORKOUT)
            openWorkoutRequests++
        }
        val data = intent?.data
        if (intent?.action == Intent.ACTION_VIEW && data?.scheme == "trainingapp" && data.host == "join") {
            data.pathSegments.firstOrNull()?.takeIf { it.isNotBlank() }?.let { inviteCode = it }
        }
    }
}

private val UiLocale: Locale = Locale.ENGLISH
