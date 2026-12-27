package me.capcom.smsgateway.modules.secrets

import android.content.Context
import org.koin.dsl.module

val secretsModule = module {
    single<SecretCipher> { KeystoreCipher() }
    single {
        SecretStore(
            get<Context>().getSharedPreferences(SecretStore.PREFERENCES_FILE, Context.MODE_PRIVATE),
            get(),
            inject(),
        )
    }
}
