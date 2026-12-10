# Case

A 3D-printed two-part case for the Feather and the BME280, designed in FreeCAD 1.1.
The sensor sits at the far end from the Feather, under its own pair of slots. Four
M2 screws go down through the top and the bottom into nuts recessed in the bottom.

<p>
  <img src="logger_case_photo.png" alt="The logger in its case, powered over USB-C" height="600">
  <img src="logger_case_freecad.png" alt="The assembly in FreeCAD, with the case see-through to show the boards, screws and nuts" height="600">
</p>

## Files

| File | What it is |
| --- | --- |
| `logger_case.FCStd` | The case: `Body_bottom` and `Body_top` |
| `assembly.FCStd` | The case with the boards, screws and nuts in place (Assembly workbench). It links to the other three FreeCAD files |
| `adafruit.FCStd` | Adafruit's models of the boards, imported from their STEP files (see [Adafruit models](#adafruit-models)) |
| `mcmaster_template.FCStd` | The screw and nut document with McMaster-Carr's geometry taken out (see [McMaster-Carr models](#mcmaster-carr-models)) |
| `fill_mcmaster_parts.py` | Makes `mcmaster.FCStd` from the template and McMaster-Carr's STEP files |
| `stl/` | The two parts to print, exported from `logger_case.FCStd` |
| `logger_case_photo.png`, `logger_case_freecad.png` | The printed case, and the assembly in FreeCAD |

## Bill of materials

| Qty | Part | Source |
| --- | --- | --- |
| 1 | ESP32-S3 Feather with 4 MB flash, 2 MB PSRAM and STEMMA QT | [Adafruit 5477](https://www.adafruit.com/product/5477) |
| 1 | BME280 temperature, humidity and pressure sensor, STEMMA QT | [Adafruit 2652](https://www.adafruit.com/product/2652) |
| 1 | STEMMA QT / Qwiic JST SH 4-pin cable, 50 mm long | [Adafruit 4399](https://www.adafruit.com/product/4399) |
| 4 | M2 × 0.4 mm socket head screw, 16 mm long, 18-8 stainless steel | [McMaster-Carr 90751A168](https://www.mcmaster.com/90751A168/) |
| 4 | M2 × 0.4 mm hex nut, 18-8 stainless steel | [McMaster-Carr 91828A111](https://www.mcmaster.com/91828A111/) |
| 1 | Case bottom | Printed from `stl/logger_case-Body_bottom.stl` |
| 1 | Case top | Printed from `stl/logger_case-Body_top.stl` |
| 1 | USB-C cable and 5 V USB power supply | |

## McMaster-Carr models

McMaster-Carr's CAD models can't be redistributed, so the repository has
`mcmaster_template.FCStd`, the screw and nut document without them. To get the
screws and nuts back into `assembly.FCStd`:

1. Download the 3-D STEP model of [90751A168](https://www.mcmaster.com/90751A168/) and
   [91828A111](https://www.mcmaster.com/91828A111/) (the CAD menu on each part's page)
   into `cad/mcmaster/`. The file names only need to start with the part number.
2. Run the fill script with FreeCAD 1.0 or newer:

   ```bash
   freecadcmd cad/fill_mcmaster_parts.py
   ```

   With the FreeCAD AppImage, run `FreeCAD_<version>.AppImage freecadcmd cad/fill_mcmaster_parts.py`.
   For STEP files somewhere else, set `MCMASTER_STEP_DIR`.

The script writes `mcmaster.FCStd`, the document `assembly.FCStd` links to. Both it
and `cad/mcmaster/` are in `.gitignore`, so McMaster-Carr's geometry stays out of the
repository. The assembly's joints refer to the screw's and nut's faces by number, so
the script warns if McMaster-Carr's models have changed since the case was designed.
Without this step, `assembly.FCStd` opens with the screws and nuts missing, and
everything else is unaffected.

## Adafruit models

`adafruit.FCStd` holds models from Adafruit's
[Adafruit_CAD_Parts](https://github.com/adafruit/Adafruit_CAD_Parts) repository,
under the MIT license in `LICENSE-adafruit.txt`:

- **ESP32-S3 Feather**, from `5323 Feather ESP32-S3/5323 Feather ESP32-S3.step`.
  Adafruit has no model of 5477, the 4 MB flash, 2 MB PSRAM board in the bill of
  materials. This is their model of 5323, the 8 MB flash, no-PSRAM version, which
  appears to have the same board and connector layout. The case binds to its circuit
  board (`Binder-ESP32-S3`). The document also holds a second, unused import of this
  model.
- **ESP32 Feather V2**, from `5400 ESP32 Feather V2/5400 ESP32 Feather V2.step`. The
  case binds to this model's USB-C connector (`Binder_USBC`).
- **BME280**, from `2652 Adafruit BME280/2652 BMP280 STEMMA QT.step`. Adafruit's file
  is named BMP280, but it's in the folder for product 2652, the BME280. The case
  binds to its circuit board (`Binder-BMP280`).

Those binders link `logger_case.FCStd` to `adafruit.FCStd`, so keep the two together.
