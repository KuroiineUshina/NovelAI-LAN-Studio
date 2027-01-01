"""Build mobile copies of the eight font families without changing original assets."""
from pathlib import Path
import logging, shutil, zlib
from fontTools import subset
from fontTools.ttLib import TTFont
from fontTools.varLib.instancer import instantiateVariableFont

def build_font(source,destination,index,chars):
    face=TTFont(source, recalcTimestamp=False)
    if 'fvar' in face:
        axes={item.axisTag:item.defaultValue for item in face['fvar'].axes}
        axes['wght']=400
        instantiateVariableFont(face,axes,inplace=True,optimize=False)
    opts=subset.Options()
    opts.hinting=False
    opts.desubroutinize=True
    opts.layout_features=['kern','liga','ccmp','mark','mkmk','locl','ljmo','vjmo','tjmo']
    opts.name_IDs=[0,1,2,3,4,5,6,7,8,9,11,13,14,16,17]
    opts.name_languages=['*']
    use=subset.Subsetter(options=opts)
    use.populate(unicodes=chars)
    use.subset(face)
    family="Studio Mobile "+str(index)
    replacements={1:family,2:"Regular",3:family+" Regular 1.1",4:family+" Regular",
        6:"StudioMobile"+str(index)+"-Regular",16:family,17:"Regular",18:family+" Regular",21:family,22:"Regular"}
    for record in face['name'].names:
        if record.nameID in replacements:
            record.string=replacements[record.nameID].encode(record.getEncoding())
    face.save(destination)
    with TTFont(destination) as out:
        cmap=set(out.getBestCmap())
        assert set(range(32,127))<=cmap
        print(source.name,len(cmap),len(zlib.compress(destination.read_bytes(),6)))
    face.close()

def main():
    logging.basicConfig(level=logging.ERROR)
    root=Path(__file__).resolve().parents[1]
    original=root/'app/src/main/res/font'
    resources=root/'build/mobile-res'
    if resources.resolve()!=resources:
        raise ValueError("Unexpected resource path")
    shutil.copytree(original.parent,resources,dirs_exist_ok=True,ignore=shutil.ignore_patterns("font"))
    dest=resources/'font'
    dest.mkdir(parents=True,exist_ok=True)
    points=set(range(32,256))|set(range(0x1100,0x1200))|set(range(0x3130,0x3190))
    points.update(range(0x2000,0x2070))
    points.update(range(0x2190,0x2200))
    points.update(range(0x3000,0x3040))
    points.update(range(0xFF01,0xFF61))
    points.update([0x20A9,0x20AC,0xFFFD])
    for i in range(0xB0,0xC9):
        for j in range(0xA1,0xFF):
            points.add(ord(bytes((i,j)).decode("euc_kr")))
    for src in (root/'app/src/main/java').rglob('*'):
        if src.suffix in {'.java','.kt'}:
            points.update(map(ord,src.read_text(encoding="utf-8")))
    for i,source in enumerate(sorted(original.glob("*.ttf")),1):
        build_font(source,dest/source.name,i,points)
    assert len(list(dest.glob('*.ttf')))==8
if __name__=="__main__":
    main()
