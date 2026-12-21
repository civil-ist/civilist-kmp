package ist.civil.compose.database.repository

class DatabaseSearchRepository(
    private val database: ist.civil.compose.database.CivilistDatabase
): ist.civil.compose.repository.SearchRepository {

    override suspend fun submitSearch(synchronizeNostrEventRequests: List<ist.civil.compose.database.model.SynchronizeNostrEventRequest>) {
        database.synchronizeNostrEventRequestDao().insert(
            synchronizeNostrEventRequests = synchronizeNostrEventRequests
        )
    }
}