# Changes

## 1.4.0 (December 31, 2026)

The number is that of the gauge from now on. The Android app was 1.3.0 before, and the iPhone app too.

- One app for Android and the iPhone, in one repository. It is written anew in Kotlin. The iPhone app had a repository of its own before. Settings, maps, drives and the pairing with the gauge stay after the update.
- iPhone: it looks and works like the Android app. New there are the quick search, the names of areas on the gauge, and the demo drives. A search goes to the internet only after a tap, also with "Allowed".
- Android: a drive can be saved as CSV with the readings of the car. All maps can be deleted in the app. A damaged map file does not hide the others. A state download that stopped goes on where it was; before, it began again.
- Both: the page "About the app" shows the version, the commit and a link to the source code.
- Both: the log has one line a minute, which tells whether the phone lets the app go on while it is locked.
- After a missed exit of a highway the new route comes in about half the time. The app asks the roads on the phone which one the car is on. Before, it waited until the car was more than 40 m from the route. The new route begins on that road.
- When you miss the next turn, too, the app looks for another route after 3 seconds and not after 8. With the route server it stays at 8.
- The menu has groups of short lines, and each line shows its present value. "Set my home" and "Forget my home" are now "My home", and "On the map" is "Your car".
- Each page of the menu has an arrow back to the menu. "Back" of the phone does the same. Before, it closed the app.
- New page "GPS": the satellites in the sky, the strength and the band of each signal, which ones are used, and all that the receiver says about the position.
- The navigation on a CMF watch, with the streets around the route, in the watch app Vela Nav. Turn it on with "Vela Nav on a CMF watch" in the menu.
- The map shows the accuracy of the GPS position. "No GPS" means that no position came for 10 seconds.
- The menu closes when you tap the search, or when another app sends a place. Before, it covered them.
- Android 13: the app no longer closes when the gauge starts its demo.

## 1.3.0 (December 31, 2026)

- On its side the app uses the whole width. The buttons are at the right edge, where a place was kept free for the hidden buttons of the system. The panels are at the left edge, and only a panel beside the camera makes room for it.
- The speed is a black sign and the limit a white one, with the word LIMIT above the number. The speed is always on the left, as on the gauge. Before, both signs were white, and on its side the order was the other way around.
- The replay of a drive has a bar to move in it, a pause, and four speeds: 1, 2, 4 and 8 times. The gauge follows; it needs version 1.3.0 for the higher speeds to look smooth.
- The route has a new color in all 19 themes. Its contrast to the ground is at least 8 to 1, where the lowest was 3.9 to 1, and it looks different from all roads, also for color-blind drivers. A route from a GPX file has the same color. The goal has a white rim on light maps.

## 1.2.0 (December 31, 2026)

- A GPX file from another app opens here: the map shows the whole route, with its length and its duration.
- "Pair a gauge" and "Unpair the gauge" in the menu. The app connects only to its own gauge. A gauge from version 1.2.0 asks before it takes the phone, and forgets it when you unpair. After the update, the app takes the first gauge that it finds, and such a gauge asks once.

## 1.1.2 (December 29, 2026)

- The map moves at the full rate of the screen, up to 120 pictures a second, while a finger moves or zooms it. Else it stays at 60 to save the battery.
- The arrow does not vanish for a moment when you move the map.
- A Mustang can take the place of the arrow on the map: "On the map" in the menu. The gauge shows it too, with a version after 1.1.0.
- The pin of the goal has a smooth outline.
- The X in the search bar shows only when there is something to close, and "Where to?" is fainter.
- A list of places opens at its top, and the keyboard closes when a finger moves the list.

## 1.1.1 (December 28, 2026)

- Each of the other routes has its own color, the same on the map, on its time and on its button. The colors differ from the roads of each theme, also for color-blind drivers.
- The text in the panel of the trip is in the middle of its height.

## 1.1.0 (December 28, 2026)

- "Internet and privacy" in the menu: never, ask me, or allowed. "Ask me" is set from the start, unless the old switch for the internet was off, which becomes "Never". The page lists what was sent.
- With the old switch off, the app still asked OpenFreeMap for the description of the map at each start. Now it sends nothing.
- Stops on the way, saved places, and a search on the internet after a tap.
- "Download a state" and "Download from an address". The app reads `.mbtiles` files, also with the Shortbread schema.
- Routes of more than 1400 km from the route server.
- A drive can be saved as GPX. All drives can be deleted at once, and the recording can be turned off.
- When parked with the gauge off and the app out of sight, the app asks for no position until the phone moves. A phone without a sensor for motion still asks every 20 seconds.
- The app also rests in a garage without a signal, and while Bluetooth is off. Before, it stayed awake there.
- The quick Bluetooth connection is only for large messages, for example squares of the map. The search for the gauge is slower while the car is parked.
- Positions from cell towers and Wi-Fi are only asked for while the GPS receiver is silent.
- Without a drive, a route or the gauge, the screen goes off after the time that is set in the phone.
- While the map stands still, the app looks for changes 10 times a second instead of 60. In the battery saver of the phone, the map draws 30 pictures a second.

## 1.0.3 (December 28, 2026)

- The units go to the gauge, for its speedometer and all other faces, and a change on the gauge comes back to the phone. This needs a gauge with a version after 1.0.0.
- A tap on the map of the gauge takes the next theme, and the app follows. This also needs the newer gauge.
- "Demo on the gauge" in the menu: a simulated drive in San Francisco on the gauge and on the phone at the same time, after a countdown of 10 seconds. It goes on until you stop it here or with the buttons of the gauge. This also needs the newer gauge.
- On its side, the speed and the speed limit are at the top right.
- N only turns the map. Before, it also moved the car to the middle of the screen.

## 1.0.2 (December 28, 2026)

- The route has round corners, also through roundabouts, on the phone and on the gauge. The arrow follows the same line.
- The line of the route is slimmer when the map is close.

## 1.0.1 (December 28, 2026)

- One panel at a time: the results of a search, a place, the menu and the route no longer lie on top of each other.
- On its side, the keyboard no longer covers the whole screen, and the results stay above it.
- The home is set in the menu, not on the card of each place. The switches for tolls and highways are with the routes.
- The sign with the speed goes away at standstill when there is no route.
- The arrow no longer blinks when you start to move the map.

## 1.0.0 (December 28, 2026)

The first release.

- Offline map with 19 themes, 11 of them after code editors. Missing squares come from the internet.
- Search for places, streets and addresses, with a history. Links and coordinates of Google Maps open in the app.
- Navigation with a voice, lanes, exits and speed limits. It has up to three routes, switches for tolls and highways, and Start, Cancel and End.
- After a wrong turn it finds a new route, also without the internet.
- The driven part of the route turns gray. Far from the next turn it only says which road to stay on.
- The arrival time follows your own pace.
- Zoom with two fingers or with + and -, during the navigation too. The gauge takes the same scale.
- Full screen, and a layout of its own for a phone on its side.
- Drives are recorded and can be replayed. The app remembers where the car is parked.
- For the gauge: position, map, route, next turn, colors, songs and calls, also while the phone is locked.
- Less work for the processor: about 70% of one core during a drive with the map on the screen, before about 100%. When parked with the gauge off and the app out of sight, it asks for the position every 20 seconds.
