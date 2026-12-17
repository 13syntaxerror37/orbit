import sys,glob,os
from PIL import Image
src,dst,cols,start=sys.argv[1],sys.argv[2],int(sys.argv[3]),sys.argv[4] if len(sys.argv)>4 else ''
fs=sorted(f for f in glob.glob(src+'/*.png') if os.path.basename(f)>=start)
ims=[Image.open(f) for f in fs]
w=400; ims=[i.resize((w,int(i.height*w/i.width))) for i in ims]
h=max(i.height for i in ims); rows=(len(ims)+cols-1)//cols; g=16
o=Image.new('RGB',(cols*w+(cols+1)*g,rows*h+(rows+1)*g),(128,128,128))
for k,i in enumerate(ims): o.paste(i,(g+(k%cols)*(w+g),g+(k//cols)*(h+g)))
o.save(dst)
