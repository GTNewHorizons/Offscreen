# Offscreen

Minecraft 1.7.10 client-only mod. Open any GUI screens in their own OS windows.

## Requirements

- lwjgl3ify
- GTNHLib
- Angelica 2.2.29 or newer

## Supports

- Native Minecraft UIs (duh)
- ModularUI2
- NEI
- Any modded screen that doesn't heavily rely on static variables

## Usage

Press F7 with a screen open to move it to a new window. Press F7 in that window to move it back.

Container GUIs (chests, machines, the inventory) work in any window, several at once. The server keeps only one
container open per player, so one of them is live and the others are dimmed snapshots: click a snapshot to make
it the live one, or press F6 over it to refresh its contents.

Set the windows' frame rate limits and VSync in Options > Video Settings > Offscreen Windows.

## API

```java
Window window = OffscreenAPI.open(() -> new MyScreen());
OffscreenAPI.push(window, () -> new OtherScreen());
OffscreenAPI.pop(window);
OffscreenAPI.close(window);
```

Open a GUI the server opens (a mod packet, a GUI factory's client open) in its own window:

```java
OffscreenAPI.open("My machine", () -> MyNetwork.requestGui(x, y, z));
```

Run code inside a window, with `mc.currentScreen` and the display size set to that window:

```java
window.runInScope(ui -> inspect(ui.getGuiScreen()));
```

Screens that need custom hosting can register a `HostUI`:

```java
UIRegistry.register(MyScreen.class, screen -> new MyHostUI((MyScreen) screen));
```

### Observing a window

Add and remove observers on the client thread. Callbacks run synchronously, so keep them short.

```java
window.addObserver(new WindowObserver() {
    @Override
    public void onFrameReady(WindowFrame frame) {
        if (!screenshotRequested) return;
        screenshotRequested = false;
        saveScreenshot(frame.width(), frame.height(), frame.readPixels());
    }
});
```

- `enter` and `restore` surround every action of the hosted screen.
- `onInputHandled` runs after the screen handled the input of a client tick. A drawn frame doesn't mean that.
- `onFrameReady` runs after the window is drawn, before it is presented. `readPixels()` returns the frame as ARGB pixels from the top left, with both OpenGL and SDL GPU. It waits for the GPU, so don't call it every frame.
- `onGuiError` receives the errors that Offscreen catches from the screen.
- `onClosed` runs once the window is destroyed.

## Building

```
./gradlew build
```

## License

MIT
