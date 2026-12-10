# Builds mcmaster.FCStd, which assembly.FCStd links to, from mcmaster_template.FCStd
# and the screw and nut STEP files downloaded from McMaster-Carr. McMaster's models
# can't be redistributed, so the repository holds the document without them.
#
# Put the two STEP files in cad/mcmaster/ (any file name starting with the part
# number), then run from anywhere with FreeCAD 1.0 or newer:
#
#   freecadcmd cad/fill_mcmaster_parts.py
#
# With the FreeCAD AppImage: FreeCAD_<version>.AppImage freecadcmd cad/fill_mcmaster_parts.py
# For STEP files elsewhere, set MCMASTER_STEP_DIR. mcmaster.FCStd and cad/mcmaster/
# are in .gitignore, so McMaster's geometry stays out of the repository.
import glob
import os
import zipfile

import Part

cad_directory = os.path.dirname(os.path.abspath(__file__))
template_path = os.path.join(cad_directory, "mcmaster_template.FCStd")
output_path = os.path.join(cad_directory, "mcmaster.FCStd")
step_directory = os.environ.get("MCMASTER_STEP_DIR", os.path.join(cad_directory, "mcmaster"))

# Which shape file in the document each part fills, and what the model looked like
# when the case was designed. The assembly's joints refer to faces and edges by
# number, so a changed model would leave them pointing at the wrong ones.
parts = [
    {"part_number": "90751A168", "member": "Part__Feature.Shape.brp", "faces": 233, "edges": 557, "volume_mm3": 58.649},
    {"part_number": "91828A111", "member": "Part__Feature001.Shape.brp", "faces": 180, "edges": 383, "volume_mm3": 17.709},
]


def find_step_file(part_number):
    matches = [
        path for path in glob.glob(os.path.join(step_directory, part_number + "*"))
        if path.lower().endswith((".step", ".stp"))
    ]
    if len(matches) != 1:
        raise SystemExit(
            f"Expected one STEP file starting with {part_number} in {step_directory}, found {len(matches)}. "
            f"Download it from https://www.mcmaster.com/{part_number}/ (CAD, 3-D STEP)."
        )
    return matches[0]


def main():
    shapes = {}
    for part in parts:
        step_path = find_step_file(part["part_number"])
        shape = Part.read(step_path)
        print(f"{part['part_number']}: {os.path.basename(step_path)}")
        if (len(shape.Faces), len(shape.Edges)) != (part["faces"], part["edges"]) or abs(shape.Volume - part["volume_mm3"]) > 0.01:
            print(
                f"  warning: this model has {len(shape.Faces)} faces, {len(shape.Edges)} edges and "
                f"{shape.Volume:.3f} mm^3, not {part['faces']}, {part['edges']} and {part['volume_mm3']}. "
                "McMaster may have changed it; check the screw and nut joints in assembly.FCStd."
            )
        shapes[part["member"]] = shape.exportBrepToString().encode()

    with zipfile.ZipFile(template_path) as template, zipfile.ZipFile(output_path, "w", zipfile.ZIP_DEFLATED) as output:
        for member in template.infolist():
            output.writestr(member.filename, shapes.get(member.filename, template.read(member)))
    print(f"wrote {output_path}")


if __name__ in ("__main__", "fill_mcmaster_parts"):  # freecadcmd sets __name__ to the file's base name
    main()
