"""Contact sheet of the round screenshots (screenshots/<px>/*.png -> screenshots/contact-<px>.png)."""
import glob, os, sys
from PIL import Image, ImageDraw
px = sys.argv[1] if len(sys.argv) > 1 else '450'
root = os.path.join(os.path.dirname(__file__), '..', 'screenshots')
files = sorted(glob.glob(os.path.join(root, px, '*.png')))
cols = 4; t = 300; pad = 12; lab = 22
rows = (len(files) + cols - 1) // cols
sheet = Image.new('RGB', (cols * (t + pad) + pad, rows * (t + pad + lab) + pad), (40, 42, 46)); d = ImageDraw.Draw(sheet)
for i, f in enumerate(files):
    x = pad + (i % cols) * (t + pad); y = pad + (i // cols) * (t + pad + lab)
    sheet.paste(Image.open(f).convert('RGB').resize((t, t)), (x, y))
    d.text((x + 4, y + t + 4), os.path.basename(f)[:-4], fill=(170, 175, 185))
out = os.path.join(root, f'contact-{px}.png'); sheet.save(out); print(out)
