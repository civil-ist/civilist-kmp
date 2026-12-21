package ist.civil.compose.extensions

import ist.civil.android.CivilistApplication
import fr.acinq.phoenix.PhoenixGlobal
import fr.acinq.phoenix.utils.preferences.GlobalPrefs
import kotlinx.coroutines.flow.Flow

actual fun getShowIntroFlow(phoenixGlobal: PhoenixGlobal): Flow<Boolean> {
    val machankuraApplication = phoenixGlobal.ctx.applicationContext as CivilistApplication
    return machankuraApplication.getGlobalPrefs().getShowIntro
}

actual fun getGlobalPrefs(phoenixGlobal: PhoenixGlobal): GlobalPrefs {
    val machankuraApplication = phoenixGlobal.ctx.applicationContext as CivilistApplication
    return machankuraApplication.getGlobalPrefs()
}