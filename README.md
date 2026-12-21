# Repeater Finder

An Android app that lists the UK amateur repeaters you are most likely to hear and work from
where you are. It uses the same prediction as [Coverant](https://github.com/tanganyika/coverant):
the Longley-Rice terrain model, over the real ground between you and each repeater.

## Installing

Download the APK from the [latest release](https://github.com/tanganyika/RepeaterFinder/releases/latest)
on your phone and open it. Android asks you to allow installs from your browser the first time.
It needs Android 8.0 or later.

## Using it

1. Allow location, or tap **Change** and type a locator, grid reference or `lat, lon`.
2. Choose **Handheld**, **Mobile** or **Base**. Set the power, aerial and height of each in Settings.
3. Tap bands and modes to filter. **Filters** also has a search, the type (repeaters, gateways,
   packet, beacons, TV, links), the order, and whether to hide what is out of reach or off the air.
4. Tap a repeater for its shift, CTCSS or colour code, bearing, and the margin each way.

The words are Coverant's: *very likely* is 30 dB or more over what the receiver needs, *likely*
20, *good* 12, *fair* 5, *marginal* 0, *needs a lift* down to −10. They go by the worse direction,
unless the order is "Easiest to hear".

## The list

The list comes from the RSGB ETCC, who run [ukrepeater.net](https://ukrepeater.net), through their
API at <https://api-beta.rsgb.online>. The site's own
[CSV files](https://ukrepeater.net/csvfiles.html) are behind a check that only lets people in, not
apps. The API has the same repeaters, and also their radiated power and aerial height, which make
better predictions. It is labelled beta, so if it ever goes away, download the CSV in a browser
and use **Settings → Open a CSV file**.

The list is kept on the phone. It is refreshed when you ask and when it is over 30 days old. With
no connection the copy on the phone is used, and an old one is refreshed when the connection returns.

## Terrain

Elevation tiles are downloaded as they are needed and kept. A path over ground that isn't on the
phone can't be predicted without a connection, so before going somewhere with no signal, type the
place and use **Settings → Download terrain** (about 20 MB for 100 km).

## How it predicts

For each repeater within range the app takes the highest ground in the 1 km square it is listed
in, reads the terrain profile to it, and works out the Longley-Rice loss. The margin is worked out
both ways: what you hear uses the repeater's listed ERP, what it hears uses your power. Where the
list doesn't say, it assumes 25 W ERP (5 W for a gateway) and an aerial 10 m up; every repeater is
taken to receive with 4.5 dBi and 1 dB of feeder.

*Extra loss*, 20 dB to start with, stands for trees, buildings and noise. Adjust it until the list
agrees with what you really hear.

`Itm.kt` is a port of Coverant's `itm.rs`. `itm.txt` in the tests holds results from the Rust code
over real terrain; the two agree to a millionth of a decibel. If Coverant's model changes, change both.

## Building

Needs a JDK 17 and the Android SDK (compile SDK 35). Runs on Android 8.0 (API 26) and later.

```sh
export JAVA_HOME=~/Android/jdk17 ANDROID_HOME=~/Android/Sdk
./gradlew testDebugUnitTest assembleRelease
adb install -r app/build/outputs/apk/release/app-release.apk
```

The release build is signed with the key named in `~/.config/repeaterfinder/signing.properties`
(or the file `REPEATERFINDER_SIGNING` names), which holds `storeFile`, `storePassword` and
`keyAlias`. Without that file it uses the SDK's debug key. Android only installs an update over an
app signed with the same key, so a build of your own can't replace a published release, or the
other way round, without uninstalling first.

## Licence

GPL-3.0-or-later, as Coverant. Elevation: Terrain Tiles (Mapzen/Tilezen on AWS Open Data) from
SRTM, EU-DEM, GMTED2010, ETOPO1 and national datasets.
