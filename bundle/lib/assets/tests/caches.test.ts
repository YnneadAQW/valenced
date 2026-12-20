import { afterEach, beforeEach, expect, test, vi } from 'vitest'

Object.assign(globalThis, { nativeLoggingHook: () => {} })

type Data = Record<string, Record<string, number>>

beforeEach(() => {
    vi.useFakeTimers()
})

afterEach(() => {
    vi.useRealTimers()
})

/** Loads the assets cache like a new process, with `data` as the saved cache and `hash` as the bundle hash. */
async function launch(data: Data | null | Error, hash: number | undefined) {
    vi.resetModules()

    const writes: Data[] = []
    vi.doMock('@valenced/modules/native', () => ({
        callNativeMethodSync() {
            if (data instanceof Error) throw data
            return data && { data: structuredClone(data), version: 2 }
        },
        async callNativeMethod(_name: string, [saved]: [Data]) {
            writes.push(structuredClone(saved))
            return null
        },
    }))
    vi.doMock('@valenced/modules/metro/patches', () => ({ mBundleHash: hash }))

    const caches = await import('../src/caches')
    return {
        caches,
        /** The data native has after the pending save. */
        saved() {
            vi.advanceTimersByTime(1000)
            return writes.at(-1)!
        },
    }
}

const icon = { name: 'icon', type: 'png' } as never

test('saves the bundle hash, and keeps it out of the assets', async () => {
    const first = await launch(null, 7)
    first.caches.cacheAsset(icon, 10)
    first.caches.markCacheComplete()

    const saved = first.saved()
    expect(saved).toEqual({ icon: { png: 10 }, $bundle: { hash: 7 } })

    const second = await launch(saved, 7)
    expect(second.caches.cache).not.toBe(second.caches.Uncached)
    expect(second.caches.cache.data).toEqual({ icon: { png: 10 } })
})

test('drops the cache when the bundle changed', async () => {
    const next = await launch({ icon: { png: 10 }, $bundle: { hash: 7 } }, 8)
    expect(next.caches.cache).toBe(next.caches.Uncached)
    expect(next.caches.cache.data).toEqual({})
})

test('drops a cache saved without a bundle hash', async () => {
    const next = await launch({ icon: { png: 10 } }, 8)
    expect(next.caches.cache).toBe(next.caches.Uncached)
})

test('runs uncached when native cannot read the cache', async () => {
    const next = await launch(new Error('not registered'), 8)
    expect(next.caches.cache).toBe(next.caches.Uncached)
})
