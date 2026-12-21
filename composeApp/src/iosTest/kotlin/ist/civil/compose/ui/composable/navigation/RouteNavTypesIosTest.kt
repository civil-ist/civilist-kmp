package ist.civil.compose.ui.composable.navigation

import androidx.navigation.NavDestinationBuilder
import androidx.navigation.compose.ComposeNavigator
import ist.civil.compose.ui.composable.navigation.routes.GroupDmConversationRoute
import ist.civil.compose.ui.composable.navigation.routes.ProposalListRoute
import ist.civil.compose.ui.composable.navigation.routes.SelectQuorumRoute
import kotlin.test.Test

class RouteNavTypesIosTest {
    @Test
    fun routesWithCustomAndCollectionArgumentsBuildOnIos() {
        val navigator = ComposeNavigator()
        NavDestinationBuilder(navigator, ProposalListRoute::class, routeTypeMap).build()
        NavDestinationBuilder(navigator, SelectQuorumRoute::class, emptyMap()).build()
        NavDestinationBuilder(navigator, GroupDmConversationRoute::class, emptyMap()).build()
    }
}
