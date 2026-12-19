# Freefall — البديل المفتوح المصدر لـ Skydive، وما تعلّمناه منه

> المشروع الذي نقصده هو **Freefall** (وليس «Freeval»):
> <https://github.com/walidboulanouar/freefall>
> وصفه الرسمي: «The #1 open-source alternative to OpenAI Skydive» — بديل مفتوح المصدر لوكيل
> سطح المكتب Skydive من OpenAI، مرخّص بـ **MIT**، مكتوب بـ **Python + Swift**، ويعمل على
> سطح المكتب (macOS) بينما Skydive منتج تجاري من OpenAI. بدأ المشروع في 15 ديسمبر 2026
> وانتشر بسرعة كبيرة.
>
> Freefall مشروع مستقل ولا علاقة له بـ OpenAI أو Google أو SkyDroid.

---

## 1. الفكرة الأساسية

Skydive (OpenAI) وكيل سطح مكتب يتحدث معك بصوت طبيعي ويقود الحاسوب مباشرة. Freefall يعيد بناء
هذه التجربة بالمفتوح المصدر، وجوهر ما يجعله «فورياً» ليس نموذجاً أسرع فقط، بل **معمارية
تتعامل مع الكلام أثناء حدوثه**:

1. **استماع دائم** مع كشف نشاط صوتي (VAD) وتقسيم الكلام إلى utterances.
2. **نصوص جزئية (partials) تصل أثناء الكلام**، لا انتظاراً لنهاية الجملة.
3. **تنفيذ محلي فوري** للأوامر الآمنة/المحلية دون أي نداء نموذج.
4. **نموذج قرارات مغلق الإجابات** (Gemini Decisions) بدل توليد نص حر في كل خطوة، فلا يوجد
   «تفكير» ظاهر ولا رحلة ذهاب وإياب لتوليد جملة.
5. **أقل مستوى تفكير ممكن** للنماذج التي قد تفكّر أصلاً (مثل نموذج الكتابة)، مع إعادة محاولة
   تلقائية إذا رفضت نقطة النهاية إعداد التفكير.
6. **تعديل المهمة الجارية بالباقي**: يكمل المستخدم جملته بعد أن بدأ التنفيذ، فيصل النص النهائي
   لاحقاً كتوجيه/إكمال للمهمة نفسها بدل انتظار انتهاء التسجيل كله.

---

## 2. مكوّنات Freefall التي درسناها

| الملف في Freefall | الدور |
|---|---|
| `audio/voice.py` | حلقة الصوت الرئيسية: الميكروفون، الجلسة الصوتية، التبديل بين الاستماع والكلام |
| `audio/early.py` | معالجة النصوص الجزئية والبدء المبكر قبل نهاية الجملة |
| `audio/utterance.py` | تجميع الكلام في utterances وتحديد بداياتها ونهاياتها |
| `audio/vad.py` | كشف نشاط الصوت (Voice Activity Detection) لتفادي إرسال الصمت للنماذج |
| `instant.py` | أوامر محلية فورية تُنفَّذ بدون استدعاء نموذج (إيقاف، فتح تطبيق…) |
| `decide/gemini_decisions.py` | استدعاء Gemini Decisions بأسئلة مغلقة وخيارات محددة |
| `providers/gemini.py` | إعداد الطلبات وأقل إعداد تفكير لكل نموذج + ميزانية الإخراج |
| `live/gemini.py` | مسار Gemini Live للجلسات الصوتية الحية |

---

## 3. «صفر تفكير» في Freefall

### 3.1 نموذج Decisions لا يفكّر أصلاً

SkyDroid (مثل Freefall) يستخدم **Gemini Decisions** (`gemini-decision-2` / `gemini-decision-1`)
الذي يجيب عن أسئلة مغلقة (`progress`، `next_action`، `target`، `risk`…) باختيار من قائمة
معايير، **دون توليد أي نص**. لا توجد خطوة «تفكير» ولا `thinkingConfig` في هذا المسار؛
إضافة الحقول غير المدعومة لنقطة النهاية قد تُرفض.

النموذج الوحيد الذي قد يحتاج تفكيراً هو **Scribe** (`gemini-4-hydrogen` افتراضياً) عند الحاجة
لنص حر (كتابة حقل). ولذلك نطلب منه أقل مستوى ممكن.

### 3.2 قاعدة `default_thinking` (منقولة حرفياً من منطق Freefall)

تُستخرج النسخة من اسم النموذج بـ `gemini-(\d+)(?:\.(\d+))?`:

| النموذج | الإعداد |
|---|---|
| Gemini 4+ وعناصره `live` / `image` / `tts` / `embedding` / `decision` | لا يُرسل `thinkingConfig` إطلاقاً |
| Gemini 4+ غيره (مثل `gemini-4-hydrogen`، `gemini-4-flash`) | `thinkingLevel: "low"` (أدنى مستوى يقبله الجيل الرابع) |
| غير Flash (Pro مثلاً) | لا يُرسل `thinkingConfig` |
| Gemini 2.x Flash | `thinkingBudget: 0` (إيقاف التفكير) |
| Gemini 3.x Flash قبل 3.8 | `thinkingLevel: "minimal"` |
| Gemini 3.8+ Flash | `thinkingLevel: "low"` (أدنى مستوى في هذه العائلة) |

### 3.3 ميزانية الإخراج `output_budget`

Gemini يحسب رموز التفكير ضمن `maxOutputTokens`، لذا تُضاف مساحة صغيرة عندما يكون التفكير
مفعّلاً:

- إذا كان الإعداد `null` أو `thinkingBudget: 0` أو `thinkingLevel: minimal` →
  `maxOutputTokens = maxTokens` كما هو (لا مساحة إضافية).
- وإلا → `max(maxTokens, min(maxTokens + 2048, 32768))`؛ الرموز غير المستخدمة لا تُحاسب.

### 3.4 إعادة المحاولة عند رفض `thinkingConfig`

بعض تركيبات النموذج/نقطة النهاية قد ترفض `thinkingConfig` بخطأ HTTP 400. عندها يعيد
`ScribeClient` المحاولة **مرة واحدة بدون `thinkingConfig`**، فإن فشلت ينتقل إلى Interactions API.

التنفيذ في SkyDroid:
- `app/src/main/java/com/itszain/skydroid/api/GeminiThinking.kt`
- `ScribeClient.composeText()` في `api/SkyHttp.kt`
- اختبارات: `GeminiThinkingTest.kt`

---

## 4. ماذا نقلنا إلى SkyDroid؟

| فكرة Freefall | تطبيق SkyDroid على أندرويد |
|---|---|
| بث صوتي حي + VAD محلي (`vad.py` + `early.py` + `stt.py`) | `audio/GeminiStt.kt` (`gemini-transcribe-live-1` WebSocket مباشر مع فك إطارات JSON الثنائية وإرسال `realtimeInput.audio`، ثم بديل تلقائي `gemini-3.5-flash-lite` مع `EnergyVad` حسّاس و`EarlySpeechDetector` يبدأ التفريغ عند وقفة 250ms قبل نهاية 500ms وطلب واحد لكل جملة)، ثم بديل أندرويد مضبوط بمهلة قصيرة (1.15s) |
| تنظيف النص الصوتي (`utterance.py`) | `SpeechAudio.cleanTranscript()` لإزالة `[BLANK_AUDIO]` و`(cough)` و`♪` |
| مؤشر عائم صغير مع فقاعة نص (`BuddyView` + `SpeechBubble`) | `overlay/VoiceOrbView.kt`: دائرة عائمة غير قابلة للنقر (`FLAG_NOT_TOUCHABLE`) أسفل الشاشة تتفاعل مع `micLevel` وتعرض كلامك لحظياً دون تغطية الشاشة |
| الأوامر الفورية بدون نموذج (`instant.py` + `open_links.py`) | `agent/InstantCommands.kt`: تمرير، صفحات، «كمان / شوية زيادة» خلال 15s، رجوع/الرئيسية/الأخيرة/الإشعارات/الإعدادات السريعة/لقطة شاشة، أوامر المتصفح فقط داخل متصفح، روابط آمنة `http/https/mailto`، تكبير/تصغير، نقر/مزدوج/مطوّل، كتابة حرفية، صوت وفلاش، وإعدادات النظام (واي فاي، بلوتوث…) |
| مطابقة التطبيقات (`ApplicationNames.swift`) | `agent/AppRegistry.kt`: إزالة حد 200 للمطابقة المحلية، +80 اسماً ومرادفاً عربياً/إنجليزياً، مطابقة أجزاء الحزمة والبادئة، وتمرير أسماء التطبيقات إلى `customVocabulary` في Live STT |
| استماع مستمر أثناء التنقل بين التطبيقات | `service/VoiceService.kt` خدمة أمامية من نوع `microphone` تعمل تلقائياً بلا نقر وتدعم التأكيد الصوتي («نعم/موافق» أو «لا/إلغاء») |
| تقييم النص الجزئي أثناء الكلام | `EagerVoiceGate` + `EagerCommand` داخل `VoiceService`: تبدأ المهمة بمجرد اكتمال أول جملة آمنة |
| أوامر محلية فورية | `EagerCommand.isStop()` لكلمات الإيقاف، و`AppRegistry.resolve()` + `prelaunchOpenApp()` لفتح التطبيق أو إعداد النظام محلياً قبل أول نداء نموذج |
| إكمال الجملة يعدّل المهمة الجارية | `AgentEngine.finishEagerListening()`: نافذة سماح (2.2 ثانية) بعد `goal_reached`، ثم يُدمج باقي النص كـ `guidance` ويمتد الهدف إلى الجملة كاملة |
| مقاطعة الكلام (barge-in) وتمييز صدى TTS | حالة `SkyCore.agentSpeaking` + `TtsSpeaker` + `VoiceService.isEcho()`: كلام المستخدم يقطع نطق الوكيل، وصدى صوت الوكيل يُتجاهل |
| إعدادات التفكير الدنيا | `GeminiThinking` + إعادة محاولة 400 في `ScribeClient` و`GeminiFlashTranscriber` |

### فروق أندرويد المتعمدة (للأمان)

- البدء المبكر محصور في **فتح تطبيق** فقط، وبعد التأكد أن الاسم يحل إلى تطبيق مثبّت فعلاً
  (مع مرادفات عربية/إنجليزية مثل «تويتر» → X، «واتساب» → WhatsApp، «الإعدادات» → Settings).
- كلمات الإيقاف تُطبَّق على **النص النهائي** فقط، حتى لا تُوقف جملة مثل «stop the timer»
  أو «توقف التايمر» عند سماع أول كلمة.
- أثناء وجود مهمة جارية، لا يُضاف كل كلام الخلفية كتوجيه؛ يلزم أن يكون الكلام أمراً، أو
  موجّهاً للوكيل، أو يحتوي كلمة توجيه قصيرة، أو حدثت مقاطعة فعلية لنطق الوكيل.
- كل حواجز الأمان الأصلية باقية: تأكيد الإجراءات الحساسة، رفض الحقول السرية، الشاشات المحمية،
  حارس التكرار والخطوات.

---

## 5. الاختبارات والتوثيق

كل ما نُقل من Freefall مغطّى باختبارات JVM خالصة تُشغَّل في CI قبل بناء الـAPK
(`gradle testDebugUnitTest` على GitHub Actions):

| المكوّن | الاختبار |
|---|---|
| تحليل الجملة الجزئية وبوابة البدء المبكر | `EagerCommandTest.kt` |
| الأوامر المحلية الفورية: التمرير، الصفحات، التكرار خلال 15s، اختصارات أندرويد والمتصفح، الروابط الآمنة، إعدادات النظام، النقر/الكتابة، والتأكيد الصوتي | `InstantCommandsTest.kt` |
| VAD بالطاقة وعدم قطع الكلام الأهدأ، بدء التفريغ مرة واحدة عند الوقفة، تنظيف النص، WAV، ومستوى الميكروفون، وحمولات STT السلكية | `SpeechAudioTest.kt` و`GeminiSttWireTest.kt` |
| أقل إعداد تفكير وميزانية الإخراج | `GeminiThinkingTest.kt` |

التفاصيل المعمارية الكاملة وأوامر البناء في [`README.md`](../README.md).

---

## 6. ترخيص وإسناد

- Freefall مرخّص **MIT**؛ حقوقه لمؤلفيه ومجتمعه. نحن لم ننسخ شيفرته، بل نقلنا أفكاره وقواعد
  إعدادات التفكير كما وثّقها المشروع.
- SkyDroid مستقل تماماً، مرخّص بشكل منفصل (راجع `README.md`)، وغير تابع لـ OpenAI أو Google
  أو فريق Freefall.
- روابط: <https://github.com/walidboulanouar/freefall> · <https://github.com/its-zain-dev/skydroid>
