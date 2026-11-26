# F2 landscape IME evidence

## Environment

```text
Device: W14_REVIEW API 36, 1920x720 px, density 320 -> 960x360 dp landscape
IME: com.google.android.inputmethod.latin (Gboard)
Alternative: com.google.android.tts VoiceInputMethodService
Screen: production LoginScreenContent (Auth Shell)
```

Raw JSON/XML/screenshots: `platform/raw/landscape-ime/`.

## Reproduced sequence

1. Login screen at 960x360dp; Account Identifier field bounds
   `(48,342)-(1872,470)`.
2. Tap field → IME shown. `dumpsys input_method` reports `mInputShown=true`,
   `mImeWindowVis=3`; the initial IME inset hint was bottom=478 px.
3. Type `rider.phase2@example.test`; the field shows the text. A subsequent
   scroll while the IME is open triggers Gboard's landscape fullscreen/extract
   editor: the app title/Sign In action are no longer in the accessibility
   tree, and the IME's own edit surface is shown.
4. Back dismisses the IME; the app form returns, the typed text is preserved,
   `Sign In` is visible and enabled, and no navigation/submission occurred
   (`no_unintended_submission=true`).
5. Alternative voice IME: `mIsInputViewShown=false`; the app remains fully
   visible (field `(48,272)-(1872,400)`, Sign In in the tree). This IME has no
   text keyboard, so it is evidence about layout, not a text-entry substitute.

## Classification

```text
LANDSCAPE_IME = NOT_PROVEN
```

The app's `imePadding` + scroll layout is correct when the IME reports finite
insets and when an alternative IME is used. In Gboard's landscape
fullscreen/extract mode the OS/IME covers the app's own controls; a human can
dismiss the keyboard to reach Sign In, and form state survives. This is an
IME/environment behavior, not a demonstrated app layout defect; no production
IME configuration was changed and no Gboard internal setting was forced.

## Not claimed

- A physical with a different IME vendor (not available).
- Simultaneous visibility of the app's Sign In button while Gboard fullscreen
  editor is active.
- A product defect fix; none is justified without a reproduced app-caused
  clipping.
