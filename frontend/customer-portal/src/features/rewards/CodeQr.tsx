import qrcode from 'qrcode-generator';
import { useMemo } from 'react';

/** The redemption code as a QR (ADR-009): it contains only the code — no URL, token or customer data. Never stored. */
export function CodeQr({ code }: { code: string }) {
  const src = useMemo(() => {
    const qr = qrcode(0, 'M');
    qr.addData(code);
    qr.make();
    return qr.createDataURL(6, 2);
  }, [code]);
  return <img src={src} alt={`QR code for ${code}`} width={168} height={168} className="mx-auto rounded border border-gray-200" />;
}
