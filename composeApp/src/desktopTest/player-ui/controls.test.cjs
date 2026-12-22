const { after, before, test } = require("node:test");
const assert = require("node:assert/strict");
const { pathToFileURL } = require("node:url");
const { resolve } = require("node:path");
const playwright = require("playwright-core");

const controls = pathToFileURL(resolve(__dirname, "../../desktopMain/resources/player-ui/controls.html")).href;
let browser;

before(async () => {
  browser = await playwright[process.env.PLAYER_BROWSER || "chromium"].launch({
    executablePath: process.env.PLAYER_EXECUTABLE,
  });
});

after(() => browser?.close());

async function player(t, options) {
  const page = await browser.newPage(options);
  t.after(() => page.close());
  page.setDefaultTimeout(3000);
  await page.clock.install();
  await page.addInitScript(() => {
    window.events = [];
    window.chrome ??= {};
    window.chrome.webview = { postMessage: message => window.events.push(message) };
  });
  await page.goto(controls);
  await page.evaluate(() => {
    window.playerControls({ controlsVisible: true, holdToSpeedEnabled: true });
    window.playerUpdate({ duration: 100, position: 30, paused: false, volumeLevel: 0.5 });
    window.events.length = 0;
  });
  return page;
}

const hidden = page => page.locator("#playerRoot").evaluate(el => el.classList.contains("chrome-hidden"));
const commands = page => page.evaluate(() => window.events.splice(0).map(e => e.type)
  .filter(type => type !== "keepChromeVisible" && type !== "cursorActivity"));

test("the wheel adjusts volume off the timeline and seeks over it or with shift", async t => {
  const page = await player(t);
  for (const selector of ["#volumeSlider", "#volumeButton", "#playerRoot"]) {
    await page.dispatchEvent(selector, "wheel", { deltaY: 100 });
    assert.deepEqual(await commands(page), ["volumeChange"]);
  }
  await page.dispatchEvent("#seek", "wheel", { deltaY: 100 });
  await page.dispatchEvent("#playerRoot", "wheel", { deltaY: 100, shiftKey: true });
  // Fine/wheel seeks coalesce: the first sends immediately, the rest of a
  // burst collapse into one trailing seek after the 250ms window.
  assert.deepEqual(await commands(page), ["scrubFinish"]);
  await page.clock.runFor(300);
  assert.deepEqual(await commands(page), ["scrubFinish"]);
  await page.dispatchEvent("#playerRoot", "wheel", { deltaX: 4, deltaY: 0.5 });
  await page.dispatchEvent("#playerRoot", "wheel", { deltaY: 3, ctrlKey: true });
  assert.deepEqual(await commands(page), []);
});

test("a wheel burst coalesces into a leading and one trailing seek", async t => {
  const page = await player(t); // duration 100s, position 30s
  for (let i = 0; i < 10; i++) {
    await page.dispatchEvent("#seek", "wheel", { deltaY: -100 }); // +5s each
  }
  const seeks = () => page.evaluate(() => window.events.splice(0)
    .filter(event => event.type === "scrubFinish").map(event => event.value));
  assert.deepEqual(await seeks(), [35000]);
  await page.clock.runFor(300);
  assert.deepEqual(await seeks(), [80000]); // latest accumulated target only
  await page.clock.runFor(1000);
  assert.deepEqual(await seeks(), []);
});

test("seek slider has fine resolution, aria time text, and disables without duration", async t => {
  const page = await player(t);
  await page.evaluate(() => {
    window.playerUpdate({ duration: 7200, position: 3600, paused: false, volumeLevel: 0.5 });
    window.events.length = 0;
  });
  const seek = page.locator("#seek");
  assert.equal(await seek.getAttribute("max"), "100000");
  assert.equal(await seek.inputValue(), "50000");
  assert.equal(await seek.getAttribute("aria-valuetext"), "1:00:00 of 2:00:00");

  // One step on a 2h film is 72ms (was ~7s at max=1000); scrubChange hints
  // coalesce to leading + trailing, the finish carries the exact target.
  await page.evaluate(() => {
    const el = document.getElementById("seek");
    for (const value of ["50001", "50002", "50003"]) {
      el.value = value;
      el.dispatchEvent(new Event("input"));
    }
  });
  const scrubEvents = () => page.evaluate(() => window.events.splice(0)
    .filter(event => event.type === "scrubChange" || event.type === "scrubFinish")
    .map(event => [event.type, event.value]));
  assert.deepEqual(await scrubEvents(), [["scrubChange", 3600072]]);
  await page.clock.runFor(60);
  assert.deepEqual(await scrubEvents(), [["scrubChange", 3600216]]);
  await page.evaluate(() => document.getElementById("seek").dispatchEvent(new Event("change")));
  assert.deepEqual(await scrubEvents(), [["scrubFinish", 3600216]]);

  // Arrows on the focused slider fine-seek 5s instead of one native step.
  await page.focus("#seek");
  await page.keyboard.press("ArrowRight");
  assert.deepEqual(await scrubEvents(), [["scrubFinish", 3605216]]);

  // Live/unknown duration disables the slider instead of seeking to 0.
  await page.evaluate(() => window.playerUpdate({ duration: 0, position: 0, paused: false }));
  assert.equal(await seek.isDisabled(), true);
});

test("seek thumbnail hover requests a frame and renders the returned card", async t => {
  const page = await player(t); // duration 100s
  await page.evaluate(() => {
    window.playerControls({ seekThumbnailsEnabled: true, durationMs: 100000 });
    window.events.length = 0;
    const el = document.getElementById("seek");
    const rect = el.getBoundingClientRect();
    el.dispatchEvent(new PointerEvent("pointermove", {
      clientX: rect.left + rect.width / 2, clientY: rect.top, bubbles: true,
    }));
  });
  const hoverEvents = () => page.evaluate(() => window.events.splice(0)
    .filter(event => event.type === "seekThumbnailHover").map(event => event.value));
  assert.deepEqual(await hoverEvents(), [50000]);
  // No frame yet: card stays hidden. A frame within 20s shows it.
  assert.equal(await page.locator("#seekThumbnailCard").isHidden(), true);
  await page.evaluate(() => window.playerControls({
    seekThumbnailImage: "data:image/jpeg;base64,/9j/",
    seekThumbnailPositionMs: 50000,
  }));
  assert.equal(await page.locator("#seekThumbnailCard").isVisible(), true);
  assert.equal(await page.locator("#seekThumbnailTime").textContent(), "00:50");
  // Leaving the seek bar hides the card and tells Kotlin to cancel.
  await page.evaluate(() => document.getElementById("seek")
    .dispatchEvent(new PointerEvent("pointerleave", { bubbles: true })));
  assert.deepEqual(await hoverEvents(), [-1]);
  assert.equal(await page.locator("#seekThumbnailCard").isHidden(), true);
});

test("motion reveals idle controls immediately and restarts the timer over video", async t => {
  const page = await player(t);
  await page.clock.runFor(3600);
  assert.equal(await hidden(page), true);
  await page.mouse.move(600, 320);
  assert.equal(await hidden(page), false);
  await page.clock.runFor(3000);
  await page.mouse.move(650, 330);
  await page.clock.runFor(900);
  assert.equal(await hidden(page), false);
  await page.clock.runFor(2800);
  assert.equal(await hidden(page), true);
});

test("pointer hover holds controls until the pointer leaves the button", async t => {
  const page = await player(t);
  await page.click("#volumeButton");
  await page.clock.runFor(3600);
  assert.equal(await hidden(page), false);
  await page.mouse.move(500, 300);
  await page.clock.runFor(3600);
  assert.equal(await hidden(page), true);
});

test("arrow keys adjust a focused volume slider without seeking", async t => {
  const page = await player(t);
  await page.focus("#volumeSlider");
  await page.keyboard.press("ArrowRight");
  assert.deepEqual(await commands(page), ["volumeChange"]);
  await page.focus("#playerRoot");
  await page.keyboard.press("ArrowRight");
  assert.deepEqual(await commands(page), ["keyboardSeekForward"]);
});

test("external player handoff is available only on supported streams", async t => {
  const page = await player(t);
  const external = page.locator("#externalPlayerButton");
  assert.equal(await external.isVisible(), false);
  await page.evaluate(() => window.playerControls({ showExternalPlayer: true, externalPlayerLabel: "Open in VLC" }));
  // Rendering is rAF-scheduled and the fake clock freezes frames.
  await page.clock.runFor(100);
  assert.equal(await external.getAttribute("aria-label"), "Open in VLC");
  assert.equal(await external.getAttribute("title"), "Open in VLC");
  await external.click();
  assert.deepEqual(await commands(page), ["external"]);
  await page.evaluate(() => window.playerControls({ showExternalPlayer: false }));
  assert.equal(await external.isVisible(), false);
});

test("space activates a focused button and only toggles playback on the video", async t => {
  const page = await player(t);
  await page.focus("#volumeButton");
  await page.keyboard.press("Space");
  assert.deepEqual(await commands(page), ["volumeChangeTemporary"]);
  await page.focus("#playerRoot");
  await page.keyboard.press("Space");
  assert.deepEqual(await commands(page), ["setPlaybackStateQuiet"]);
});

test("the first touch reveals hidden controls without pausing playback", async t => {
  const page = await player(t, { hasTouch: true });
  await page.clock.runFor(3600);
  assert.equal(await hidden(page), true);
  await commands(page);
  await page.touchscreen.tap(540, 300);
  await page.clock.runFor(300);
  assert.equal(await hidden(page), false);
  assert.deepEqual(await commands(page), []);
  await page.touchscreen.tap(700, 300);
  await page.clock.runFor(300);
  assert.deepEqual(await commands(page), ["setPlaybackStateQuiet"]);
});

test("Tab reveals video controls and holds them while keyboard focus is inside", async t => {
  const page = await player(t);
  await page.clock.runFor(3600);
  await page.keyboard.press("Tab");
  assert.equal(await hidden(page), false);
  await page.focus("#volumeSlider");
  await page.clock.runFor(3600);
  assert.equal(await hidden(page), false);
  await page.focus("#playerRoot");
  await page.clock.runFor(3600);
  assert.equal(await hidden(page), true);
});

test("Space restores the original speed on release or focus loss", async t => {
  const page = await player(t);
  for (const blur of [false, true]) {
    await page.keyboard.down("Space");
    await page.clock.runFor(300);
    if (blur) await page.evaluate(() => window.dispatchEvent(new Event("blur")));
    await page.keyboard.up("Space");
    assert.deepEqual(await page.evaluate(() => window.events.splice(0)
      .filter(event => event.type === "setPlaybackSpeed" || event.type === "setPlaybackStateQuiet")
      .map(event => [event.type, event.value])), [["setPlaybackSpeed", 2], ["setPlaybackSpeed", 1]]);
  }
});

test("the wheel leaves scrolling inside player menus alone", async t => {
  const page = await player(t);
  await page.keyboard.press("a");
  await commands(page);
  await page.dispatchEvent("#audioTrackList", "wheel", { deltaY: 100 });
  assert.deepEqual(await commands(page), []);
});

// --- Enhanced-port player UI (swarm3/test-gaps.md #1/#3): these features
// grew controls.js by ~1,100 lines with no test coverage. ---

test("configurable skip seconds drive button labels and the seek toast", async t => {
  const page = await player(t);
  await page.evaluate(() => window.playerControls({
    controlsVisible: true, skipBackwardSeconds: 3, skipForwardSeconds: 30,
  }));
  assert.equal(await page.locator("#seekBackLabel").textContent(), "-3s");
  assert.equal(await page.locator("#seekForwardLabel").textContent(), "+30s");
  assert.equal(await page.locator("#seekBackButton").getAttribute("aria-label"), "-3s");

  await page.click("#seekForwardButton");
  assert.deepEqual(await commands(page), ["seekForward"]);
  assert.equal(await page.locator("#playerToastText").textContent(), "+30s");
  assert.equal(
    await page.locator("#playerToast").evaluate(el => el.classList.contains("visible")),
    true,
  );
  // Toast auto-hides; an invalid configured value falls back to 10s.
  await page.clock.runFor(2000);
  assert.equal(
    await page.locator("#playerToast").evaluate(el => el.classList.contains("visible")),
    false,
  );
  await page.evaluate(() => window.playerControls({ skipBackwardSeconds: 0 }));
  assert.equal(await page.locator("#seekBackLabel").textContent(), "-10s");
});

test("quality chooser lists variants, marks the selected one and reports picks", async t => {
  const page = await player(t);
  assert.equal(await page.locator("#qualityButton").isVisible(), false);
  await page.evaluate(() => window.playerControls({
    controlsVisible: true,
    showQuality: true,
    qualityItems: [
      { label: "1080p", detail: "8 Mbps", isSelected: true },
      { label: "720p", detail: "4 Mbps", isSelected: false },
      { label: "480p", isSelected: false },
    ],
  }));
  assert.equal(await page.locator("#qualityButton").isVisible(), true);
  await page.click("#qualityButton");
  assert.equal(await page.locator("#qualityModal").isVisible(), true);
  const rows = page.locator("#qualityOptionList .track-row");
  assert.equal(await rows.count(), 3);
  assert.equal(await rows.nth(0).evaluate(el => el.classList.contains("selected")), true);
  assert.match(await rows.nth(1).textContent(), /720p/);
  await rows.nth(1).click();
  assert.deepEqual(
    await page.evaluate(() => window.events.splice(0)
      .filter(event => event.type === "selectQuality")
      .map(event => [event.type, event.value])),
    [["selectQuality", 1]],
  );
});

test("night mode and sync-by-ear controls send their commands", async t => {
  const page = await player(t);
  await page.evaluate(() => window.playerControls({
    controlsVisible: true,
    showNightMode: true,
    nightModeValueLabel: "Low",
    showAudioDelay: true,
    audioDelayMs: 125,
    showCenterMix: true,
    centerMixLevelDb: 4,
    syncByEarHeardCaptured: true,
  }));
  // Night Mode lives in the audio panel; sync-by-ear in the subtitle style rail.
  await page.click('[data-command="audio"]');
  assert.equal(await page.locator("#nightModeSection").isVisible(), true);
  assert.equal(await page.locator("#nightModeToggle").textContent(), "Low");
  await page.click("#nightModeToggle");
  assert.deepEqual(await commands(page), ["nightModeCycle"]);

  assert.equal(await page.locator("#audioDelaySection").isVisible(), true);
  assert.equal(await page.locator("#audioDelayValue").textContent(), "+0.125s");
  await page.click("#audioDelayPlus");
  await page.click("#audioDelayReset");
  assert.deepEqual(
    await page.evaluate(() => window.events.splice(0)
      .filter(event => event.type.startsWith("audioDelay"))
      .map(event => [event.type, event.value])),
    [["audioDelayDelta", 25], ["audioDelayReset", 0]],
  );

  assert.equal(await page.locator("#centerMixSection").isVisible(), true);
  assert.equal(await page.locator("#centerMixValue").textContent(), "+4 dB");
  await page.click("#centerMixMinus");
  await page.click("#centerMixReset");
  assert.deepEqual(
    await page.evaluate(() => window.events.splice(0)
      .filter(event => event.type.startsWith("centerMix"))
      .map(event => [event.type, event.value])),
    [["centerMixDelta", -1], ["centerMixReset", 0]],
  );

  await page.evaluate(() => {
    window.events.length = 0;
    document.getElementById("syncByEarHeard").click();
    document.getElementById("syncByEarSaw").click();
  });
  assert.deepEqual(await commands(page), ["syncByEarHeard", "syncByEarSaw"]);
});

test("customizable toolbar hides, overflows and aligns buttons", async t => {
  const page = await player(t);
  await page.evaluate(() => window.playerControls({
    controlsVisible: true,
    showQuality: true,
    toolbarAlignment: "center",
    toolbarButtons: [
      { id: "quality", placement: "bar" },
      { id: "subtitles", placement: "hidden" },
      { id: "audio", placement: "overflow" },
      { id: "sources", placement: "bar" },
    ],
  }));
  await page.clock.runFor(100);
  const layout = await page.evaluate(() => {
    const byId = id => document.querySelector(`[data-layout-id="${id}"]`);
    return {
      align: document.querySelector(".action-row")?.dataset.align,
      subtitlesHidden: byId("subtitles").classList.contains("config-hidden"),
      audioOverflow: byId("audio").classList.contains("config-overflow"),
      qualityVisible: !byId("quality").hidden && !byId("quality").classList.contains("config-hidden"),
      overflowToggleVisible: !document.getElementById("overflowToggleButton").hidden,
    };
  });
  assert.deepEqual(layout, {
    align: "center",
    subtitlesHidden: true,
    audioOverflow: true,
    qualityVisible: true,
    overflowToggleVisible: true,
  });
  // Expanding overflow reveals the overflowed button.
  await page.click("#overflowToggleButton");
  assert.equal(
    await page.evaluate(() => document.querySelector(".action-pill")
      .classList.contains("overflow-expanded")),
    true,
  );
});

test("movie recommendations card shows, opens items and dismisses", async t => {
  const page = await player(t);
  const card = page.locator("#movieRecommendationsCard");
  assert.equal(await card.evaluate(el => el.classList.contains("visible")), false);
  await page.evaluate(() => window.playerControls({
    controlsVisible: true,
    movieRecommendationsVisible: true,
    movieRecommendationStage: 1,
    movieRecommendationItems: [
      { id: "tt1", type: "movie", title: "First Pick", poster: "" },
      { id: "tt2", type: "movie", title: "Second Pick", poster: "" },
    ],
  }));
  assert.equal(await card.evaluate(el => el.classList.contains("visible")), true);
  assert.equal(await card.getAttribute("aria-hidden"), "false");
  const items = page.locator("#movieRecommendationsList .movie-recommendation-item");
  assert.equal(await items.count(), 2);
  await items.nth(1).click();
  assert.deepEqual(
    await page.evaluate(() => window.events.splice(0)
      .filter(event => event.type === "openMovieRecommendation")
      .map(event => [event.type, event.value])),
    [["openMovieRecommendation", 1]],
  );
  await page.click("#movieRecommendationsDismiss");
  assert.deepEqual(await commands(page), ["dismissMovieRecommendations"]);
  // Dismissed + controls hidden: the card must not come back on its own.
  await page.evaluate(() => window.playerControls({
    controlsVisible: false, movieRecommendationsDismissed: true,
  }));
  assert.equal(await card.evaluate(el => el.classList.contains("visible")), false);
});

test("playback info opens with its sections rendered", async t => {
  const page = await player(t);
  await page.evaluate(() => window.playerControls({
    controlsVisible: true,
    streamInfoSections: [
      {
        title: "Video",
        name: "HEVC 2160p",
        items: [{ label: "Codec", value: "hevc" }, { label: "Bitrate", value: "18 Mbps" }],
      },
    ],
  }));
  await page.click("#streamInfoButton");
  assert.deepEqual(await commands(page), ["streamInfo"]);
  assert.equal(await page.locator("#streamInfoModal").isVisible(), true);
  assert.match(await page.locator("#streamInfoModal").textContent(), /HEVC 2160p/);
  assert.match(await page.locator("#streamInfoModal").textContent(), /18 Mbps/);
});

test("T/C/R/PageUp/PageDown shortcut parity with the Compose path", async t => {
  const page = await player(t);
  await page.focus("#playerRoot");
  // T toggles the audio modal like A.
  await page.keyboard.press("t");
  assert.equal(await page.locator("#audioModal").isVisible(), true);
  await page.keyboard.press("t");
  await page.clock.runFor(400);
  assert.equal(await page.locator("#audioModal").isVisible(), false);
  // C opens sources outside Live TV, toggles closed.
  await page.keyboard.press("c");
  assert.equal(await page.locator("#sourceModal").isVisible(), true);
  assert.deepEqual(await commands(page), ["sources"]);
  await page.keyboard.press("c");
  await page.clock.runFor(400);
  assert.equal(await page.locator("#sourceModal").isVisible(), false);
  // R with selectable quality opens the quality modal.
  await page.evaluate(() => window.playerControls({
    showQuality: true,
    qualityItems: [{ id: "auto", label: "Auto", detail: "", isSelected: true }],
  }));
  await page.focus("#playerRoot");
  await page.keyboard.press("r");
  assert.equal(await page.locator("#qualityModal").isVisible(), true);
  await page.keyboard.press("r");
  await page.clock.runFor(400);
  assert.equal(await page.locator("#qualityModal").isVisible(), false);
  // R without quality and PageUp/PageDown delegate to the runtime.
  await page.evaluate(() => window.playerControls({ showQuality: false, isLiveTv: true }));
  await page.focus("#playerRoot");
  await page.keyboard.press("r");
  await page.keyboard.press("PageUp");
  await page.keyboard.press("PageDown");
  await page.keyboard.press("c");
  assert.deepEqual(await commands(page), [
    "keyboardQuality", "keyboardChannelNext", "keyboardChannelPrevious",
    "keyboardLiveChannelsOrSources",
  ]);
});

test("? and F1 toggle shortcut help; held toggle keys do not flicker", async t => {
  const page = await player(t);
  await page.focus("#playerRoot");
  await page.keyboard.press("?");
  assert.equal(await page.locator("#shortcutHelpModal").isVisible(), true);
  assert.match(await page.locator("#shortcutHelpModal").textContent(), /PageUp \/ PageDown/);
  await page.keyboard.press("Escape");
  await page.clock.runFor(400);
  assert.equal(await page.locator("#shortcutHelpModal").isVisible(), false);
  await page.focus("#playerRoot");
  await page.keyboard.press("F1");
  assert.equal(await page.locator("#shortcutHelpModal").isVisible(), true);
  await page.keyboard.press("F1");
  await page.clock.runFor(400);
  assert.equal(await page.locator("#shortcutHelpModal").isVisible(), false);
  // Repeat keydown for a toggle key is swallowed; Shift+letter does nothing.
  await page.focus("#playerRoot");
  await page.evaluate(() => {
    for (const init of [
      { code: "KeyA", key: "a" },
      { code: "KeyA", key: "a", repeat: true },
      { code: "KeyA", key: "a", repeat: true },
    ]) {
      document.dispatchEvent(new KeyboardEvent("keydown", { bubbles: true, ...init }));
    }
  });
  assert.equal(await page.locator("#audioModal").isVisible(), true);
  await page.keyboard.press("Escape");
  await page.clock.runFor(400);
  await page.focus("#playerRoot");
  await page.keyboard.press("Shift+A");
  assert.equal(await page.locator("#audioModal").isVisible(), false);
});

test("cast button only appears when a Cast route is available", async t => {
  const page = await player(t);
  const cast = page.locator("#castButton");
  assert.equal(await cast.isVisible(), false);
  await page.evaluate(() => window.playerControls({ castAvailable: true, castLabel: "Cast" }));
  assert.equal(await cast.isVisible(), true);
  await cast.click();
  assert.deepEqual(await commands(page), ["cast"]);
  await page.evaluate(() => window.playerControls({
    castAvailable: false, castDeviceName: "Living Room TV",
  }));
  assert.equal(await cast.isVisible(), true);
  assert.match(await cast.getAttribute("aria-label"), /Living Room TV/);
});

test("live TV repurposes Sources as Live Channels and follows live_channels placement", async t => {
  const page = await player(t);
  // User hid Sources in the toolbar but kept Live Channels on the bar:
  // in live the pill button must follow live_channels, not sources.
  await page.evaluate(() => window.playerControls({
    controlsVisible: true,
    isLiveTv: true,
    showSources: false,
    liveChannelsLabel: "Channels",
    toolbarButtons: [
      { id: "sources", placement: "hidden" },
      { id: "live_channels", placement: "bar" },
    ],
  }));
  await page.clock.runFor(100);
  const sources = page.locator("#sourcesButton");
  assert.equal(await sources.isVisible(), true);
  assert.equal(await page.locator("#sourcesLabel").textContent(), "Channels");
  assert.equal(
    await sources.evaluate(el => el.classList.contains("config-hidden")),
    false,
  );
  await sources.click();
  assert.deepEqual(await commands(page), ["keyboardLiveChannelsOrSources"]);
  // Q in live is channels too, never the sources modal.
  await page.focus("#playerRoot");
  await page.keyboard.press("q");
  assert.deepEqual(await commands(page), ["keyboardLiveChannelsOrSources"]);
  assert.equal(await page.locator("#sourceModal").isVisible(), false);
});

test("toolbar editor entry lives behind overflow and sends customizeButtons", async t => {
  const page = await player(t);
  await page.evaluate(() => window.playerControls({
    controlsVisible: true,
    customizeButtonsLabel: "Player buttons",
  }));
  await page.clock.runFor(100);
  // Overflow toggle is available even with no customized overflow buttons.
  assert.equal(await page.locator("#overflowToggleButton").isVisible(), true);
  assert.equal(
    await page.locator("#customizeButtonsButton").evaluate(
      el => el.classList.contains("config-overflow"),
    ),
    true,
  );
  await page.click("#overflowToggleButton");
  await page.click("#customizeButtonsButton");
  assert.deepEqual(await commands(page), ["customizeButtons"]);
});

test("held plain-skip repeats coalesce into leading and trailing seeks", async t => {
  const page = await player(t); // duration 100s, position 30s
  await page.evaluate(() => {
    window.playerControls({ controlsVisible: true, skipForwardSeconds: 10 });
    window.events.length = 0;
    for (let i = 0; i < 5; i++) {
      document.dispatchEvent(new KeyboardEvent("keydown", {
        code: "ArrowRight", key: "ArrowRight", repeat: i > 0, bubbles: true,
      }));
    }
  });
  const seeks = () => page.evaluate(() => window.events.splice(0)
    .filter(event => event.type === "scrubFinish").map(event => event.value));
  assert.deepEqual(await seeks(), [40000]); // first repeat lands immediately
  await page.clock.runFor(300);
  assert.deepEqual(await seeks(), [80000]); // repeats sum into one trailing seek
  await page.clock.runFor(1000);
  assert.deepEqual(await seeks(), []);
});
