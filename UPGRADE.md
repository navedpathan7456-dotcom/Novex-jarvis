# NOVEX JARVIS - Master Upgrade (kya badla, kaise chalayein)

## 3 jagah update karni hai
1. **Cloudflare Worker**: `WORKER.TXT` ka poora code Worker editor me paste karke Deploy karein. (Bindings pehle jaise: AI, MEMORY.)
2. **Web app (index.html)**: is repo ko GitHub par push karein (GitHub Pages se live ho jayega).
3. **Android APK**: `android/` badalne par GitHub Actions apne aap APK banata hai (Actions -> Build Android APK -> artifact). Naya APK install karein.

## Naya kya hai
- Jarvis ab aapko **Boss** bolta hai, aapki baat exact follow karta hai, aur problem dikhe to "Boss, ye dekhiye" se khud batata hai.
- **Kisi bhi bhasha** me samajhta aur jawab deta hai (Hindi, Urdu, Hinglish, Punjabi, Bengali, Tamil, Arabic, Spanish...). Bol-chaal me language menu me bhi 11 nayi bhashayein.
- **Prompt Maker**: "ek achha prompt bana do: ..." (ChatGPT/Claude/image/video/coding ke liye ready prompt).
- **Hologram**: naya `/blueprint` endpoint 24-60 parts ka detailed 3D model banata hai, har part ka naam aur kaam chat me list hota hai.
- **Hearing**: zyada patience (2.2 sec chup tak sunta hai), 5 candidates me se sabse confident sentence chunta hai.
- **Phone control**: tap by percent (`tap_xy`), `swipe`, aur **Agent** (multi-step: screen padho -> AI se agla step -> karo). Paise/delete/uninstall jaise kaam Agent khud nahi karta, aapse permission maangta hai.
- **Jarvis Call**: "mujhe 10 minute baad call karna" -> phone asli incoming call ki tarah baje (lock screen par bhi), ANSWER dabane par Jarvis message bolta hai. Battery 15% se kam hone par Jarvis khud call karta hai.
- **Face Lock**: app khulne par phone ka apna face/biometric check lagta hai. Settings me ON/OFF. Background me 20 sec se zyada jaane par dobara lock.
- Chat dock se **Commands** icon hata diya.

## Zaroori baatein
- Face Lock phone ke andar enrolled face/fingerprint use karta hai. Isliye **phone me sirf apna chehra enroll rakhein**. Agar biometric nahi hai to phone PIN maangta hai.
- Android me "Jarvis" bolkar (background voice) kiye gaye commands face lock se nahi rukte, kyunki wo app ke bahar chalte hain.
- Jarvis Call ke liye notification aur "full screen / display over other apps" permission dein. Accessibility service ON rakhein (phone control ke liye).
- Asli network phone call (jo band phone par bhi aaye) ke liye Twilio jaisi paid service chahiye; ye version phone ke andar hi call jaisa ring karta hai.

## v2 patch (is baar kya badla)
- **Lag fix**: sab animation loops ab ~30fps par, hologram ka extra glow pass phone par band, canvas resolution kam. Phone garam/atakna kam hoga.
- **Sunna fix**: APK ke andar WebView me browser wala speech API chalta hi nahi tha (isliye Jarvis sunta nahi tha). Ab hologram mic bhi native recogniser use karta hai, error aaye to Jarvis batata hai (permission / internet / engine), aur bolte waqt "SUN RAHA HOON: ..." live dikhta hai.
- **Hologram parts panel**: model ke neeche har part ki poori list (naam + kaam), tap karo to highlight + bolta hai.
- **Call notes**: har call khatam hone par (kaun, kab, kitni der, incoming/outgoing/missed) khud save. Bolo: "call notes".
- Android kisi bhi app ko normal phone call ki awaaz record ya beech me bolne nahi deta; isliye call me Jarvis bol/sun nahi sakta, sirf Jarvis Call (app wali) me.

## v2 hologram (GPU)
- Hologram ab three.js (WebGL) se banta hai: scan-line sweep, reveal effect, flicker, depth fade, glow dots, projector base ke 3 rings, light beam, floating particles, HUD corners + telemetry.
- Labels, tap-to-select, explode, hand control pehle jaisi hi chalti hain (camera maths same rakha hai).
- Agar phone me WebGL ya internet (three.js load) na ho to purana renderer apne aap chalta hai.

## v2 Face ID (Jarvis aapko pehchane)
- Bolo ya likho: **"mera chehra save karo"** (ya chips me SAVE MY FACE dabao). Camera khulta hai, 5 pose (seedha, left, right, upar, muskurana) me chehra leta hai.
- Save sirf 128 numbers ka template hota hai, phone ke andar (localStorage). Photo save nahi hoti aur kuch upload nahi hota.
- App kholne ke ~6 sec baad Jarvis chupke se check karta hai: pehchana to "Welcome back, Boss", nahi pehchana to batata hai.
- Commands: "mujhe pehchano" / "face check", "face recognition off/on", "face delete karo".
- Library: @vladmandic/face-api 1.7.13 (jsDelivr se pehli baar ~7 MB models download hote hain, phir cache).
- **Zaroori**: ye chehra pehchaan Jarvis ko Boss se baat karne ke liye hai, security lock nahi. Photo dikhakar dhoka diya ja sakta hai. Asli lock phone ka apna Face Lock hi hai (Settings me ON rakhein).

## Free awaaz (bina ElevenLabs)
- Chips: VOICE (awaaz badlo), SPEED (raftaar), **DEEP** (awaaz ki gehraai/pitch: .7 se 1.1). Default pitch ab .85 (thoda gehri, shant Jarvis jaisi).
- Behtar awaaz ke liye phone me: Settings > Text-to-speech > Google Speech Services > Install voice data, English (UK) male aur Hindi voices download karo.

## Jarvis British awaaz (free, offline, hamesha)
Sherpa-onnx ka "TTS Engine" app phone ke system awaaz engine ki tarah lagta hai. Ek baar default banao to **sab jagah** wahi awaaz: app ke jawab, hologram parts, wake-word jawab aur call mode ki greeting.
1. Browser me kholo: https://k2-fsa.github.io/sherpa/onnx/tts/apk-engine.html
2. arm64-v8a + `en` + `tts-engine` + `vits-piper-en_GB-...` (alan ya koi British male) APK download karke install karo (~80 MB).
3. App me bolo "jarvis voice setup" (ya JARVIS VOICE chip). TTS settings khulengi: Preferred engine = Sherpa.
4. Awaaz ki raftaar VOICE/SPEED chips se; Hindi ke liye phone ki Google awaaz alag rehti hai (engine English-only hai).
- Call mode: "call utha lo" bolne par Jarvis call uthata hai, speaker on karta hai, isi awaaz me greeting bolta hai. Android normal call ke andar audio bhejne nahi deta, isliye ye speaker ke raaste kaam karta hai (phone ke hisaab se kam-zyada saaf).

## Hindi + English dono awaaz (JTts)
- Naya `JTts.kt`: English -> Sherpa/Piper British engine (agar install hai), Hindi -> Google engine. Devanagari text apne aap Hindi awaaz se bolta hai.
- Phone ka default engine badalna **zaroori nahi**: app khud sahi engine chunta hai. Engine na mile ya fail ho to default engine par chalta hai, chup nahi rehta.
- App ke jawab (WebView), wake-word jawab, Jarvis call ring aur call mode, teeno ab isi do-engine layer se bolte hain.
- Setup: "jarvis voice setup" bolo, status dikhega (English READY / Hindi READY).

## Fix: English bhi Google awaaz me bol raha tha
- Pehle app ki language Hindi hone par English jumle bhi Google Hindi awaaz se bolte the. Ab awaaz **text ki script** se chunti hai: Devanagari = Hindi (Google), baaki sab = English (Sherpa British).
- "jarvis voice setup" ab test jumla bolta hai aur "Awaaz report" dikhata hai ki English/Hindi asal me kaun sa engine chal raha hai (ya Sherpa fail hokar default par gaya).

## v3: Agent aur phone control upgrade
- Agent ab screen ko list ki tarah dekhta hai (button / textbox / switch + jagah), 25 step tak (max 3 minute), fail hone par retry aur doosra tareeka.
- Tap: text, icon description ya view id se; zaroorat par seedha finger tap. Type: box khud dhoondhta hai. Naya `press_enter`.
- Lambe / multi-step command seedha Agent ko jaate hain ("whatsapp pe Rahul ko hi bhejo"). Zabardasti chalane ke liye: "agent: ...". Rokne ke liye: "kaam roko".
- Command processing ab UI ko freeze nahi karta. Background mic atke to khud restart hota hai.
- Agent sirf screen chalata hai (call/SMS/settings actions nahi); pay/delete wale button khud nahi dabata; password box me type nahi karta.
- Update: index.html aur android/ dono GitHub par push karein, naya APK install karein, Accessibility dobara OFF/ON karein.
