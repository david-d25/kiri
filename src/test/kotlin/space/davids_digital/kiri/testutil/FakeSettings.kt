package space.davids_digital.kiri.testutil

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import org.mockito.Mockito.mock
import space.davids_digital.kiri.orm.repository.SettingRepository
import space.davids_digital.kiri.orm.service.SettingOrmService
import space.davids_digital.kiri.service.CryptographyService
import kotlin.properties.ReadOnlyProperty

/**
 * Settings that live in memory and can be changed by a test at any moment.
 */
class FakeSettings(vararg initial: Pair<String, Any?>) :
    SettingOrmService(mock(SettingRepository::class.java), mock(CryptographyService::class.java)) {
    val values = mutableMapOf(*initial)

    override fun declareString(key: String, defaultValue: String, encrypt: Boolean) = property(key, defaultValue)
    override fun declareBoolean(key: String, defaultValue: Boolean, encrypt: Boolean) = property(key, defaultValue)
    override fun declareLong(key: String, defaultValue: Long, encrypt: Boolean) = property(key, defaultValue)
    override fun listen(key: String): SharedFlow<String?> = MutableStateFlow(values[key] as String?)

    @Suppress("UNCHECKED_CAST")
    private fun <T> property(key: String, defaultValue: T) =
        ReadOnlyProperty<Any?, T> { _, _ -> (values[key] ?: defaultValue) as T }
}
