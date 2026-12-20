// Initialize init libraries
import '@valenced/react/init'
import '@valenced/json-storage/init'

import { callNativeMethod } from '@valenced/modules/native'
import { onRunApplication } from '@valenced/react/native'
import { noop } from '@valenced/utils/callback'
import { onError } from '~index'

const unsub = onRunApplication(() => {
    unsub()

    // Loader purges its caches and restarts the app when this never arrives.
    // Loaders without that watchdog reject the call.
    callNativeMethod('valenced.app.started', []).catch(noop)

    try {
        // @as-require
        import('./start')
    } catch (e) {
        onError(e)
    }
})

// Run all init plugins
// @as-require
import '~/plugins/init'
// @as-require
import '@valenced/plugins/init'

declare module '@valenced/modules/native' {
    export interface NativeMethods {
        'valenced.app.started': [[], null]
    }
}
