## Image and screen descriptions {#descriptions}

Karsa can describe the focused image, the whole screen and the view of the rear camera, and answer questions about them. Descriptions come from one of these:

- An AI service, such as Gemini, Claude or OpenAI, with your own API key. See [](#descriptions-ai-services).
- A model that runs on the phone, with nothing sent over the network. See [](#descriptions-on-device).

Text in images is recognized on the phone and needs none of these.

Settings for descriptions are on two screens: **Image and screen descriptions** turns descriptions on and opens Live recognition; **AI services** chooses what makes the descriptions. Descriptions need a phone or tablet: they aren't available on watches and TVs.

### Set up image and screen descriptions {#descriptions-set-up}

1. Set up an AI service or on-device AI. See [](#descriptions-set-up-service) or [](#descriptions-on-device-download).
2. Go to **Image and screen descriptions** and turn on **Detailed image descriptions**.
3. Read the dialog about what is sent and to whom, then choose **Turn on**.

If you run **Describe image** while **Detailed image descriptions** is off, Karsa shows the dialog **Get detailed image descriptions?**. **Turn on** turns the setting on and describes the image; **No thanks** leaves it off, and Karsa reads only the text in the image.

The first time you run **Describe screen**, Karsa shows the **Screen description** dialog about the screenshot that is sent. Choose **Turn on** to describe the screen.

### Image and screen descriptions settings {#descriptions-settings}

**Image and screen descriptions** has these settings:

- **Detailed image descriptions** (off by default): **Describe image** sends the focused image to the AI service for descriptions, or to the on-device model, for a full description.
- **AI service for descriptions**: the AI service and model that describe images and screens, answer questions about them and describe the camera view in Live recognition. See [](#descriptions-service-per-use).
- **Automatic descriptions for text in images**: Karsa reads the text in an image when focus moves to it. Choose **All images**, **Unlabelled images only** (the default) or **Don't describe images**. Text is recognized on the phone.
- **Cyrillic text recognition**: downloads and deletes the text recognition models for languages written in Cyrillic, such as Russian, Ukrainian and Serbian. See [](#descriptions-cyrillic-text). Not on watches.
- **Live recognition**: opens the Live recognition settings screen. See [](#descriptions-live-recognition). Only on devices with a camera.
- **Take picture and describe** > **Framing guidance** (off by default) and **Turn on the torch when dark** (off by default): see [](#descriptions-take-picture-framing). Only on devices with a camera.

### Cyrillic text recognition {#descriptions-cyrillic-text}

Text recognition reads Cyrillic text with a model for the language, which you download first. Karsa uses the model of the speech language, or of the first phone language, that is written in Cyrillic. Without the model, only Latin letters are read, and Karsa says once that the model isn't downloaded.

1. Go to **Image and screen descriptions** > **Cyrillic text recognition**.
2. Choose the language. Its model, a few megabytes, is downloaded, with the model of Latin letters the first time, so that text in both is read. On mobile data, a confirmation dialog opens first.

To stop a download, choose the language again. To delete a model, choose a downloaded language, then **Delete**. The model of Latin letters is deleted with the last language.

The models come from the Tesseract OCR project and are read by Tesseract on the phone. Recognition is slower than for other scripts.

### Describe an image {#descriptions-describe-image}

1. Move focus to an image.
2. Run **Describe image**. It is in the Karsa menu, and you can assign it to a gesture or a key. See [](#descriptions-commands).

Karsa opens the **Image description** window with the description, and the text found in the image. In the window you can copy the description, rate it, and ask questions about the image. See [](#descriptions-questions).

When no detailed description can be made, Karsa reads the text in the image and says why, for example "Can't get a more detailed image description" with the reason, or "Connect to the internet for a more detailed image description."

To have the description read aloud without the window, run **Speak image description** instead.

### Describe the screen {#descriptions-describe-screen}

Run **Describe screen**. Karsa takes a screenshot, sends it with the items on the screen, and opens the **Screen description** window with a description of the screen. You can ask questions about the screen in the window. See [](#descriptions-questions).

To have the description read aloud without the window, run **Speak screen description** instead.

**Describe screen** is available only in phone languages that it supports. Screenshots of secure windows, such as some banking apps, can't be taken.

### Ask questions about an image or the screen {#descriptions-questions}

Questions go to the same AI service or on-device model as the description.

In the **Image description** or **Screen description** window:

- **Ask by voice** records a question with the speech recognizer chosen in **Typing** > **Dictation**, sends it and reads the answer. **Stop listening** ends the recording. See [](#typing).
- **Type a question** opens a text field. Type the question and choose **Ask**.

Each answer stays in the window, so you can ask follow-up questions about the same image or screen.

To ask without opening a description first, run **Ask about image** or **Ask about screen**:

1. Move focus to an image, for **Ask about image**.
2. Run the command. Karsa takes a screenshot of the image or the screen and starts recording.
3. Say the question. Recording stops after a pause in speech, or when you run the command again.

Karsa sends the question and reads the answer. When recording can't start, a text field opens instead: type the question and choose **Ask**. Until you have agreed to send screenshots to the AI service, these commands run **Describe image** or **Describe screen** instead, which show the dialog for that agreement.

### Commands for descriptions {#descriptions-commands}

These commands are in the **Image and screen descriptions** category in **Commands**, where you can assign them to gestures and keys and add them to the Karsa menu. See [](#commands).

- **Take picture and describe**: takes a picture with the rear camera and describes it. See [](#descriptions-take-picture).
- **Describe image**, **Speak image description** and **Ask about image**: describe the focused image in a window, describe it aloud, or answer a spoken question about it.
- **Describe screen**, **Speak screen description** and **Ask about screen**: the same for the whole screen.
- **Share image of focused item** and **Share screenshot**: take a screenshot of the focused item or the whole screen and open the Android share sheet with it, to send it to another app. Needs Android 11 or later. Secure windows are black in the screenshot.
- **Report AI response**: opens a problem report with the last text an AI model gave, such as a description or an answer. See [](#help).


The **Live recognition** category has a command for each Live recognition mode, such as **Live recognition: Scenes**, and **Stop Live recognition**. See [](#descriptions-live-recognition).

For default gestures and keyboard shortcuts, see [](#appendix-gestures) and [](#appendix-keyboard-shortcuts).

#### AI agent {#descriptions-agent}

In **Commands**, assign a gesture to **Start or stop AI agent task** or add it to the Karsa menu. Say what you want to do, such as “Open YouTube and search for jazz”. Use **Type AI agent task** to write your request. Run either command again to stop.

In **AI services**, **AI agent for text** and **AI agent for images** follow your main service by default. You can choose a different service and model for each. Choose a model that accepts images for the second one. When you use the on-device model, it handles both.

Karsa can follow simple requests like “Go home” or “Open Shopee” without asking an AI service. If several apps match, choose one from the list. For a longer task, try “Open Shopee and search for shoes”. On Android 11 or later, Karsa can also find text in pictures and ask a visual model to locate an icon.

Karsa asks separately for permission to send text and images the first time it needs each. Your choice applies to future tasks with the same service. Karsa asks again if you change services. To clear both permissions, choose **AI services** > **Revoke AI agent permissions**. Images can include private information from the whole app window.

The agent can choose the wrong button and send a message, delete data or make a payment without asking you first. To have Karsa ask before continuing when another app opens unexpectedly, turn on **Confirm when switching apps** in **AI services**. This setting is off by default.

In **AI services** > **AI agent**, choose the step and request limits, retries and progress announcements. By default Karsa asks whether to continue after 12 requests or before sending a fifth image. The service may charge for each request. Turn on **Confirm every agent action** to review steps before the agent acts.

Run **Last agent result** to read or copy the answer. If a task fails, **Copy diagnostics** gives you the service, model and error details to include in a problem report. Starting another task or locking the phone clears the result.

#### AI view {#descriptions-ai-view}

In **Commands**, assign **AI view** to a gesture or add it to the Karsa menu. Open an app and run the command. Karsa asks the model to group the items on this screen and name unclear controls. Swipe through the result and double-tap an item to use it in the app. Go back to close the view.

In **Layout options**, choose **Edit items** and select an item to rename, move, hide or change its section. Choose **Change layout with AI** to give instructions such as “Put search first.” Choose **Open automatically on this screen** to use the saved layout when you return. A saved layout can open without contacting the model. If the app changes, use **Generate again**.

In **AI services** > **AI view**, choose models, set request limits or exclude apps. On Android 11 or later Karsa can read text locally and use images for missing controls. The agent and AI view share permissions for the same service. Once you allow images, Karsa can send them automatically. A layout that relies on temporary screen coordinates lasts for the current session.

Under **Saved layouts**, select a layout to export, delete or restore it. Exports contain the app identifier, a screen identifier and rules for order, grouping and visibility. Labels and field values stay on your device. Use **Import layout** to review the app and item count before replacing a matching layout.

#### AI actions reading control {#descriptions-ai-actions}

The **AI actions** reading control runs **Describe screen**, **Speak screen description**, **Ask about screen**, **Describe image**, **Speak image description**, **Ask about image**, **Share image of focused item** and **Share screenshot**, **Start or stop AI agent task** and **Type AI agent task**. It needs Android 11 or later.

1. Choose the **AI actions** reading control.
2. Swipe up or down to choose an action.
3. Double-tap to run it.

Double-tap runs the action that the reading control announced until focus moves. **AI actions to include**, in **Reading controls**, chooses which actions the reading control offers; all are included by default. Actions that aren't available are left out. For reading controls, see [](#commands).

### Take a picture and describe it {#descriptions-take-picture}

**Take picture and describe** opens a screen that takes one picture with the rear camera and describes it as **Describe image** does, with the same window for questions. It is available only on devices with a camera.

1. Run **Take picture and describe**. Karsa says "Hold the phone steady" and takes the picture.
2. Read the description, and ask questions about the picture if you need to.
3. To take another, choose **Take another picture**.

Karsa asks for the camera permission the first time.

#### Framing guidance {#descriptions-take-picture-framing}

With **Framing guidance** on, in **Image and screen descriptions** > **Take picture and describe**, Karsa finds the text in the camera view before it takes the picture and says how to move the phone:

1. Run **Take picture and describe**. Karsa says "Point the camera at the text".
2. Follow the instructions: "Move left", "Move right", "Move up", "Move down", "Move closer", "Move farther" or "Hold still". Up and down are towards the top and bottom of the screen. An instruction is spoken when it changes, at most every 1.5 seconds.
3. When the text is framed and the phone has been still for about a second, Karsa plays a sound and takes the picture.

**Take picture** takes the picture at any time. When no text is found within 5 seconds, Karsa says "No text found" once; the picture is then taken only with **Take picture**, or once text is found and framed.

The **Framing guidance** check box, under the button on the Take picture and describe screen, turns the setting on or off. When it changes before the picture is taken, the camera starts again with or without guidance, and Karsa says "Point the camera at the text" or "Hold the phone steady".

The guidance uses the text that text recognition finds on the phone, a few frames each second; nothing is sent until the picture is described. It can't see the edges of a page, or text that is entirely out of view. When text recognition isn't available, Karsa says "Hold the phone steady" and takes the picture as without guidance.

**Turn on the torch when dark** works with **Framing guidance** on: when the light sensor reads less than 10 lux, Karsa turns on the torch. The torch turns off when the picture is taken or the screen is left.

### AI services {#descriptions-ai-services}

**AI services**, in the main Karsa settings, chooses what describes images and screens and answers questions about them. The same service is used by Live recognition, by translation with the **AI service** option and by other features that use AI. Descriptions and translation can each use another service; see [](#descriptions-service-per-use).

The screen has these items:

- **AI service**: the service in use. It lists only the services that are set up, and **None**.
- A settings item for each service: **Gemini settings**, **Claude settings**, **OpenAI (ChatGPT) settings**, **Mistral settings**, **Groq settings**, **OpenRouter settings**, **Ollama Cloud settings**, **Qwen settings**, **Zhipu GLM settings**, **Baichuan settings**, **DeepSeek settings**, **Kimi settings**, **Hunyuan settings**, **SiliconFlow settings** and **Other service settings**. The item of the service in use says **In use**; the item of a service that isn't set up says **Not set up**.
- **On-device AI**: see [](#descriptions-on-device).
- **Keep recognition models loaded** and **Model download server**: see [](#descriptions-model-settings).

#### Set up a service {#descriptions-set-up-service}

1. Go to **AI services** and open the settings of a service, such as **Claude settings**.
2. For **Other service**, choose **Address** and enter the address of a service with an OpenAI-compatible chat API and image input. The address must start with `https://`.
3. Choose the API key item, such as **Claude API key**. Choose **Get a key** to open the website of the service and create a key, where the service offers one. Paste the key and choose **Save**.
4. Choose the model item, such as **Claude model**. Karsa gets the list of models for your key. Choose a model, or choose **Enter a model name** and type it. When the list can't be fetched, Karsa shows why and opens a field for the model name.

The list shows only models that answer chat requests and, where the service says which models take images, those that take images. Models for speech, transcription, image generation, embeddings and moderation aren't listed. The model in use is always listed. To use a model that isn't listed, choose **Enter a model name**.

A service is set up once it has an address, an API key and a model. If no other service is in use, Karsa uses a service as soon as it is set up. To remove a key, clear the field and choose **Save**. When the service in use loses its key or model, Karsa uses the next service that is set up, or **None**.

API keys stay on the phone: exported settings don't include them. See [](#profiles).

#### Choose the AI service {#descriptions-choose-service}

1. Go to **AI services** > **AI service**.
2. Choose a service, or **None** to turn AI descriptions off.

When no service is set up, Karsa says "No AI service is set up. Set one up in its settings below."

The **AI service** reading control, off by default, changes the same setting. Swipe up or down to switch between the services that are set up; Karsa says the name of the service. **None** isn't in it. With fewer than two services set up, Karsa says "Only one AI service set up" or "No AI service set up" and the setting stays. Add it in **Reading controls**; see [](#commands). The **AI service: next value** and **AI service: previous value** commands, in **Setting values**, do the same without selecting the reading control.

#### AI service for descriptions and translation {#descriptions-service-per-use}

Descriptions and translation can each use a service other than the one in **AI services** > **AI service**, such as Gemini for descriptions and DeepSeek for translation:

1. Go to **Image and screen descriptions** > **AI service for descriptions**, or **Translation** > **AI service for translation**. The translation setting is shown while **Translation service** is **AI service**.
2. Choose **Same as AI services** (the default), or a service that is set up.
3. For a service, choose its model: **Model in** _service_ **settings**, a model from the list of the service, or **Enter a model name**.

When the chosen service is no longer set up, the setting shows "not set up", and the service in **AI services** is used. While **Use on-device AI** is on, the on-device model is used for both. Other features, such as voice commands with AI, use the service in **AI services**. The **AI service** reading control changes only the service in **AI services**.

#### Gemini settings {#descriptions-gemini}

**Gemini settings** has two items:

- **Gemini API key**: the key from Google AI Studio. **Get a key** opens the page that creates one.
- **Gemini model**: **Automatic** (the default) uses Gemini Flash, and Gemini Flash-Lite when Flash is busy. You can choose another model from the list Google gives for your key; Karsa asks Flash-Lite when that model is busy or takes too long. The list shows only Gemini models that describe images, and the model in use.

On the free tier of the Gemini API, Google can keep what it receives and use it to improve its products.

#### What is sent {#descriptions-privacy}

Images, screenshots and questions that you send are sent to the service in use. Before the first image goes to a service, Karsa shows a dialog with the address of the service, such as api.anthropic.com; its own terms and privacy policy apply. With **Use on-device AI** on, nothing is sent.

### On-device AI {#descriptions-on-device}

On-device AI describes images and screens with a vision model on the phone, with no API key and nothing sent over the network after the download. It is slower than an AI service and uses more battery. It needs a phone with a 64-bit ARM processor and enough memory for the model, and isn't available on watches.

While **Use on-device AI** is on, **Describe image**, **Describe screen**, questions, Live recognition and translation with the **AI service** option use the model on the phone instead of the AI service. **Detailed image descriptions** must also be on.

#### Download a model {#descriptions-on-device-download}

1. Go to **AI services** > **On-device AI**.
2. Choose **Model**, then choose a model. The list shows the size of each model, the memory it needs and a short note, and marks models that are **downloaded** or **experimental**. It lists only the models that the phone has enough memory for, and the ones already downloaded.
3. Choose **Download model**, which shows the size of the download. On mobile data, Karsa asks first.
4. When the download finishes, turn on **Use on-device AI**.

**Gemma 4 E2B** is the recommended model, and the default on phones with enough memory for it. On other phones the default is the largest model that fits. Experimental models may not work well.

Some models support only some languages. For example, the **SmolVLM2** models support only English, and **LFM2.5-VL 450M** doesn't support Russian. When the phone language isn't supported by the model and the language is downloaded in **Translation** > **On-device languages**, Karsa translates questions into English on the phone and the answers back into the phone language, for **Describe image**, **Describe screen**, questions and Live recognition. Without the downloaded language, questions and answers go to the model untranslated. See [](#translation-on-device).

While the model downloads, the item shows how far it is and the time left, and Karsa announces each quarter of the download and "Model downloaded" at the end. A notification shows the progress. Tap the item to stop; the download continues where it stopped when you start it again. Karsa checks the downloaded file and deletes it if it doesn't match the model.

To use a file that you downloaded yourself, choose **Use a model file from storage** and pick a Gemma 4 `.litertlm` file. Karsa says "Model installed" or that the file isn't a supported model.

#### On-device AI settings {#descriptions-on-device-settings}

- **Use on-device AI** (off by default): describe with the model on the phone. Available once a model is downloaded.
- **Model**: the model to use.
- **Download model**: downloads the chosen model. Shown until it is downloaded.
- **Manage models**: lists downloaded models and unfinished downloads, with the storage they use. Choose one and **Delete** to free its storage.
- **Use a model file from storage**: installs a model file from storage.
- **Time limit for answers**: how long Karsa waits for an answer, from 1 to 10 minutes. The default is 3 minutes. **Describe screen** takes longer than **Describe image**.
- **Shorter screen descriptions** (off by default): **Describe screen** asks for fewer details, so the answer comes sooner.
- **Processor**: **CPU**, **GPU** or **NPU**. Shown only on phones where the model can run on the GPU or the NPU. With **NPU**, Karsa uses the model built for that NPU, and **Model** can't be changed.

While the model loads and works, Karsa plays a sound that repeats. You can turn these sounds off in **Sound and vibration** > **Individual sounds and vibrations**. See [](#sound).

#### Memory {#descriptions-on-device-memory}

The model loads on the first request and runs in its own process. Before it loads a model, Karsa checks that the phone has enough free memory and, if not, says "Not enough free memory" with the name of the model. If Android stops the model for lack of memory, Karsa says so. In both cases, close some apps or choose a smaller model.

**Ignore on-device AI memory limits**, in **Developer settings**, lists every model, lets you choose any downloaded one and loads it without checking for free memory.

### Model settings {#descriptions-model-settings}

These two settings are in **AI services** and in **Typing** > **Dictation**, and apply to on-device AI models and to the speech recognition models of dictation:

- **Keep recognition models loaded**: how long models stay in memory after use: **Unload after use** (the default), **5 minutes**, **15 minutes**, **30 minutes** or **Until Karsa stops**. The on-device AI model always stays loaded for at least 2 minutes after a request. With **Until Karsa stops**, the on-device AI model loads when Karsa starts.
- **Model download server**: **Hugging Face** (the default) or **hf-mirror.com**, for places where Hugging Face can't be reached.

### Live recognition {#descriptions-live-recognition}

The **Live recognition** screen describes what the rear camera sees. Open **Image and screen descriptions** > **Live recognition** to configure it, then choose **Open Live recognition**, or start a mode with the **Live recognition** reading control or commands. It isn't available on devices without a camera, on watches or on TVs.

Live recognition settings include:

- **Open Live recognition**: opens the camera screen to toggle modes and adjust Ask or the torch.
- **Run without preview** (off by default): starts Live recognition without opening a window, camera preview, or controls. If camera permission or AI consent is still missing, Karsa asks once before running without a preview. Two-finger tap skips the current result and two-finger scrub stops recognition. Locking the screen or pausing Karsa stops recognition too.
- **Point and Speak direction**: chooses **Read above the fingertip** or **Read below the fingertip**.
- **Turn on the torch when dark**: shown on devices with a camera flash.
- **Ask question**: sets the question sent when **Ask** mode runs.

Karsa plays the **Live recognition started** and **Live recognition stopped** sounds when recognition turns on and off. By default they match the Karsa Remote connected and disconnected sounds. You can replace or mute either sound in **Sound and vibration** > **Sound themes** or **Individual sounds and vibrations**.

Each mode turns on and off by itself, with a check box on the screen:

- **Scenes**: describes what the camera sees.
- **Text**: reads text in the camera view. Text is recognized on the phone.
- **Point and Speak**: reads the text at your fingertip in the camera view. Choose **Read above the fingertip** (the default) or **Read below the fingertip**.
- **People detection**: describes people in the camera view.
- **Door detection**: describes doors in the camera view.
- **Ask**: answers a question or request about each new camera view, such as "Is the light on?" or "Tell me when you see a bus stop sign". See [](#descriptions-live-recognition-ask).
- **Color detection**: names the colors in the centre of the camera view, such as "Dark blue", "Light gray" or "Red and white", or says "Mixed colors" when no color covers enough of it. A color is spoken when it changes and has held for about half a second. Light and dark depend on the light and on the automatic exposure of the camera. Colors are recognized on the phone.
- **Light level**: reads the light level from the light sensor: **Dark**, **Dim light**, **Normal light**, **Bright light** or **Very bright light**. It doesn't use the camera.
- **Light level tone**: plays a continuous tone whose pitch rises with the brightness of the rear camera view, from 200 Hz in the dark to 1600 Hz in sunlight. The tone plays at the volume of Karsa sounds, and stops when the mode is turned off or the screen is left.

The status line says **Camera on** or **Camera off**. Karsa asks for the camera permission the first time a mode needs it.

On devices with a camera flash, two check boxes follow the modes. See [](#descriptions-live-recognition-torch).

Descriptions can be wrong. Don't rely on them to move around safely. People and doors are described from the image only, without distances.

#### Use Live recognition {#descriptions-live-recognition-use}

1. Choose the **Live recognition** reading control. It needs Android 11 or later.
2. Swipe up or down to choose a mode. Karsa says the mode and whether it is on.
3. Double-tap to turn the mode on or off. The Live recognition screen opens if it isn't open.

While the screen is open:

- Two-finger tap: stops speech and reads the next result.
- Two-finger scrub: turns off every mode and closes the screen.

Results are read with the Karsa voice, also while other audio plays. The microphone is used only by **Dictate question**. Leaving the screen, locking the phone, pausing Karsa or turning off every mode turns off the camera.

#### Torch {#descriptions-live-recognition-torch}

The Live recognition screen has two check boxes for the torch of the rear camera. They are only on devices with a camera flash.

- **Torch**: turns the torch on or off while the camera is on. It can't be checked while the camera is off. The torch stays as set until the camera turns off, or until **Light level** or **Light level tone** is turned on.
- **Turn on the torch when dark** (off by default): while the camera is on, Karsa turns on the torch when the light sensor reads less than 10 lux, and turns it off when the reading reaches 50 lux. Karsa says "Torch, on" or "Torch, off" when it does. Choosing **Torch** by hand stops this until the camera turns off. The torch doesn't turn on by itself while **Light level** or **Light level tone** is on, as the light of the torch changes what they measure, and turning on one of them turns the torch off.

The torch turns off with the camera: when the screen is left, the phone is locked, Karsa is paused or stops, or every mode that uses the camera is turned off.

#### Ask {#descriptions-live-recognition-ask}

While **Ask** is on, the Live recognition screen shows a **Question** field under it, with two buttons:

- **Set question**: makes the text in the field the question. **Done** on the keyboard does the same.
- **Dictate question**: records the question with Karsa dictation, which stops after a pause in speech, and sets it. **Stop dictation** stops recording. Karsa asks for the microphone permission the first time.

The question is sent with each camera image, at the same rate as **Scenes**, and the answer is read. The same answer isn't read again for 30 seconds, and nothing is read when the view doesn't answer the question. Results aren't read while the question is recorded. A new question applies at once, and stays set until it is changed, also after the screen is closed. Clearing the field and choosing **Set question** removes the question.

When **Ask** is turned on, Karsa says the question, or **No question set**. Without a question, **Ask** sends nothing.

#### What describes the camera view {#descriptions-live-recognition-ai}

**Scenes**, **Point and Speak**, **People detection**, **Door detection** and **Ask** use the same as **Describe image**:

- With **Use on-device AI** on, the model on the phone. Nothing leaves the phone.
- Otherwise the AI service in use, such as Gemini or Claude, which gets a camera image every few seconds.
- With Gemini as the AI service, the Gemini Live API, which gets a camera image every few seconds. Karsa reads the text of the answer.

Before the first camera image goes to a service, Karsa shows the dialog **Send camera images to Gemini?**, or for other services **Send camera images to** and the address of the service, such as api.anthropic.com. Choose **Send images**. A rejected API key, a used-up usage limit or repeated failures turn off the modes that use AI, and Karsa says so.

### Karsa Camera {#descriptions-karsa-camera}

**Karsa Camera** takes photos and records videos with spoken guidance, alignment tones, and vibration feedback. You can open it from the home screen icon, from the Karsa menu, from a gesture command, or from **Recognition and AI** > **Karsa Camera**.

Swipe up or down on **Mode** to switch between **Selfie and group**, **Object and scene**, **Document scan**, **Pro manual**, and **Video**. Swipe up or down on **Lens and zoom** to move between available physical lenses and zoom stops on the device.

- **Selfie and group**: frames one, two, or more people, checks open eyes and head angle when enabled, suggests Ultra-wide when a group is too close, and takes the photo automatically after a countdown or steady hold.
- **Object and scene**: downloads a small offline object model the first time you use it, announces detected object names, and guides framing toward any object or a target object you pick or dictate.
- **Document scan**: reuses text framing guidance and turns on the torch in low light so documents stay sharp.
- **Pro manual**: adjusts exposure, ISO, shutter speed, manual focus distance, white balance, and optional RAW+JPEG capture where supported by the camera.
- **Video**: records stabilized video at 1080p or 4K and pauses spoken prompts while the microphone records.

Karsa Camera saves captures straight to **DCIM/Karsa Camera** and stays ready for the next shot. Open **Gallery** in the bottom corner to browse recent captures, share them, delete them, open them in your gallery app, or describe a photo with Karsa AI.

On supported phones, Karsa Camera uses camera manufacturer extensions (**Auto**, **HDR**, **Night**, **Portrait**, **Face retouch**), Ultra HDR photos on Android 14 and later, screen flash for front selfies, horizon auto-leveling, blur and low-light warnings, and gentle enhancement for standard photos.

### Error messages {#descriptions-errors}

When a description or answer fails, Karsa says what failed, for example:

- The service didn't accept the API key. Check the key in **AI services**.
- The usage limit of the service or the API key has been reached.
- The service is busy, or took too long to answer.
- There is no internet connection.
- "No AI service is in use. Set one up or choose one in AI services settings."

For other errors, Karsa says the error code and the first sentence of the message from the service, in English.
