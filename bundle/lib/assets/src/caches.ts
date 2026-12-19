import { mBundleHash } from '@valenced/modules/metro/patches'
import {
    callNativeMethod,
    callNativeMethodSync,
} from '@valenced/modules/native'
import { debounce } from '@valenced/utils/callback'
import type { Metro } from '@valenced/modules/types'
import type { Asset } from './types'

const ExpectedCacheVersion = 2

export const Uncached: Cache = {
    data: {},
    version: ExpectedCacheVersion,
}

/**
 * Reserved data key with the hash of the bundle the cache was built for.
 * Only in the saved cache, so the native cache format stays the same.
 */
const BundleKey = '$bundle'

// In-memory cache
export let cache: Cache = readCache() ?? Uncached

if (cache.version !== ExpectedCacheVersion) {
    Uncached.outdated = true
    cache = Uncached
} else if (cache !== Uncached) {
    // Asset module IDs only fit the bundle they came from
    const bundle = cache.data[BundleKey] as { hash?: number } | undefined
    delete cache.data[BundleKey]
    if (bundle?.hash !== mBundleHash) cache = Uncached
}

function readCache() {
    try {
        return callNativeMethodSync('valenced.caches.assets.read', [])
    } catch (e) {
        nativeLoggingHook(
            `\u001b[31mUnable to read assets cache: ${e}\u001b[0m`,
            2,
        )
        return null
    }
}

export interface Cache {
    data: {
        [key: Asset['name']]: {
            [key: Asset['type']]: Metro.ModuleID
        }
    }
    version: number
    /** Indicates if the loader cache on an outdated format */
    outdated?: boolean
}

const save = debounce(() => {
    callNativeMethod('valenced.caches.assets.write', [
        mBundleHash === undefined
            ? cache.data
            : { ...cache.data, [BundleKey]: { hash: mBundleHash } },
    ])
}, 1000)

/**
 * Whether the cache has every packager asset. Saving before complete would save a partial cache,
 * used by subsequent loads causing issues like assets not being found.
 */
let complete = cache !== Uncached

export function markCacheComplete() {
    complete = true
    save()
}

export function cacheAsset(asset: Asset, moduleId: Metro.ModuleID) {
    const reg = (cache.data[asset.name] ??= {})
    reg[asset.type] = moduleId

    if (complete) save()
}

declare module '@valenced/modules/native' {
    interface NativeMethods {
        'valenced.caches.assets.read': [[], Cache | null]
        'valenced.caches.assets.write': [[data: Cache['data']], void]
    }
}
