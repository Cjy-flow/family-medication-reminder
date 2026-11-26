// A keyboard can resize the layout viewport or just the visual viewport.
export function keyboardViewportState({referenceHeight,innerHeight,visualHeight,offsetTop=0,scale=1,width,focused,wasOpen=false,touch=true}) {
  const open=touch && width<1024 && Math.abs(scale-1)<0.05 && (focused || wasOpen) && referenceHeight-visualHeight>140
  return {open:Boolean(open),inset:open ? Math.max(0,innerHeight-visualHeight-offsetTop) : 0}
}
