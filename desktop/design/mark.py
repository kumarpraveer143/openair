"""OpenAir mark geometry (512 box): Timidlly's ring and leaf, with the ring opened and one leaf leaving it."""
import math
GREEN='#019961'
def ring_open(cx,cy,R,r,b):
    p=lambda rho,sgn:(cx+rho*math.cos(math.radians(45)+sgn*math.asin(b/rho)),cy-rho*math.sin(math.radians(45)+sgn*math.asin(b/rho)))
    a,b_,c,d=p(R,1),p(R,-1),p(r,-1),p(r,1)
    f=lambda q:f'{q[0]:.2f} {q[1]:.2f}'
    return f'M{f(a)}A{R} {R} 0 1 0 {f(b_)}L{f(c)}A{r} {r} 0 1 1 {f(d)}Z'
def leaf(cx,cy,s):  # rises to top right
    h=s/2
    return f'M{cx-h:g} {cy+h:g}A{s} {s} 0 0 1 {cx+h:g} {cy-h:g}A{s} {s} 0 0 1 {cx-h:g} {cy+h:g}Z'
def mark(cx=234,cy=282,R=112,r=63,b=48,lx=333,ly=183,s=108): return ring_open(cx,cy,R,r,b)+leaf(lx,ly,s)
TILE='M160.5 0H351.5A160.5 160.5 0 0 1 512 160.5V351.5A160.5 160.5 0 0 1 351.5 512H160.5A160.5 160.5 0 0 1 0 351.5V160.5A160.5 160.5 0 0 1 160.5 0Z'
def svg(d,n,tile=GREEN,fg='#fff'): return f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 512 512" width="{n}" height="{n}">'+(f'<path fill="{tile}" d="{TILE}"/>' if tile else '')+f'<path fill="{fg}" d="{d}"/></svg>'
if __name__=='__main__':
    V={'1':mark(),'2':mark(R=116,r=60,b=52,s=116,lx=338,ly=178,cx=230,cy=286),'3':mark(cx=240,cy=276,R=104,r=60,b=46,s=104,lx=322,ly=194),'4':mark(cx=238,cy=276,R=112,r=66,b=47,s=112,lx=326,ly=188)}
    h=''.join(f'<div style="display:inline-block;margin:14px;font:13px sans-serif">{svg(d,190)} {svg(d,48)} {svg(d,24)} {svg(d,16)}<br>{k}</div>' for k,d in V.items())
    open('mark.html','w').write(h)
