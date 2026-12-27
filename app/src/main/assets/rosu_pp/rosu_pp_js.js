/*
 * osu! Companion WASM bridge for rosu-pp 4.0.1 (July 2026 osu! PP rework).
 * Third-party calculation engine: rosu-pp / rosu-map / rosu-mods (MIT License, MaxOhn)
 * and osu! difficulty/performance formulas (MIT License, ppy Pty Ltd).
 */
(function () {
  let wasm = null;
  const textEncoder = new TextEncoder();

  function errorMessageForCode(code) {
    switch (code) {
      case 1: return 'Invalid or empty beatmap payload';
      case 2: return 'Failed to decode .osu beatmap';
      case 3: return 'Beatmap flagged as suspicious by rosu-pp';
      case 4: return 'Failed to convert beatmap mode';
      case 5: return 'Non-finite calculation output';
      default: return 'rosu-pp calculation error (code ' + code + ')';
    }
  }

  function calculate(bytes, opts) {
    if (!wasm) {
      throw new Error('rosu-pp WASM not initialized');
    }
    if (!(bytes instanceof Uint8Array) || bytes.length === 0) {
      throw new Error('Invalid or empty beatmap payload');
    }

    const modeNum = (opts && typeof opts.mode === 'number') ? opts.mode : -1;
    const modsInput = opts ? opts.mods : '';
    let modsBitmask = 0;
    let modsBytes = null;
    if (typeof modsInput === 'number' && Number.isFinite(modsInput) && modsInput >= 0) {
      modsBitmask = Math.trunc(modsInput) >>> 0;
    } else if (typeof modsInput === 'string' && modsInput.length > 0) {
      modsBytes = textEncoder.encode(modsInput);
    }

    const accuracy = (opts && Number.isFinite(opts.accuracy)) ? opts.accuracy : 100.0;
    const misses = (opts && Number.isFinite(opts.misses) && opts.misses > 0) ? (Math.trunc(opts.misses) >>> 0) : 0;
    const combo = (opts && Number.isFinite(opts.combo) && opts.combo > 0) ? Math.trunc(opts.combo) : -1;
    const clockRate = (opts && Number.isFinite(opts.clockRate) && opts.clockRate > 0) ? opts.clockRate : -1.0;
    const lazer = (opts && opts.lazer) ? 1 : 0;

    const osuLen = bytes.length;
    const osuPtr = wasm.alloc(osuLen);
    if (!osuPtr) {
      throw new Error('WASM allocation failed');
    }

    let modsPtr = 0;
    const modsLen = modsBytes ? modsBytes.length : 0;
    try {
      new Uint8Array(wasm.memory.buffer, osuPtr, osuLen).set(bytes);
      if (modsLen > 0) {
        modsPtr = wasm.alloc(modsLen);
        if (!modsPtr) {
          throw new Error('WASM mods allocation failed');
        }
        new Uint8Array(wasm.memory.buffer, modsPtr, modsLen).set(modsBytes);
      }

      const code = wasm.calculate_all(
        osuPtr,
        osuLen,
        modeNum,
        modsBitmask,
        modsPtr,
        modsLen,
        accuracy,
        misses,
        combo,
        clockRate,
        lazer
      );
      if (code !== 0) {
        throw new Error(errorMessageForCode(code));
      }

      return {
        starRating: wasm.out_stars(),
        pp: wasm.out_pp(),
        ar: wasm.out_ar(),
        cs: wasm.out_cs(),
        od: wasm.out_od(),
        hp: wasm.out_hp(),
        clockRate: wasm.out_clock_rate(),
        maxCombo: wasm.out_max_combo()
      };
    } finally {
      if (modsPtr) {
        wasm.dealloc(modsPtr, modsLen);
      }
      wasm.dealloc(osuPtr, osuLen);
    }
  }

  const api = {
    GameMode: { Osu: 0, Taiko: 1, Catch: 2, Mania: 3 },
    calculate: calculate
  };

  globalThis.__rosuModule = api;
  globalThis.__rosuInit = async function (wasmInput) {
    if (wasm) return api;
    let instance;
    if (typeof wasmInput === 'string') {
      const resp = await fetch(wasmInput);
      if (!resp.ok) {
        throw new Error('Failed to load WASM: HTTP ' + resp.status);
      }
      if (typeof WebAssembly.instantiateStreaming === 'function') {
        try {
          const res = await WebAssembly.instantiateStreaming(resp.clone(), {});
          instance = res.instance;
        } catch (_) {
          const buf = await resp.arrayBuffer();
          const res = await WebAssembly.instantiate(buf, {});
          instance = res.instance;
        }
      } else {
        const buf = await resp.arrayBuffer();
        const res = await WebAssembly.instantiate(buf, {});
        instance = res.instance;
      }
    } else {
      const res = await WebAssembly.instantiate(wasmInput, {});
      instance = res.instance;
    }
    wasm = instance.exports;
    api.__wasm = wasm;
    return api;
  };
})();
