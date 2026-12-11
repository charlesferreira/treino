import { Resend } from 'resend';

export interface Mailer {
  sendCode(to: string, code: string): Promise<void>;
}

// The e-mail is interface: what happened and what the reader needs, nothing about how it works.
export const codeMail = (code: string) => ({
  subject: `Seu código do Treino: ${code}`,
  text: `Seu código para entrar no Treino é ${code}.\n\nEle vale por 10 minutos. Se não foi você que pediu, ignore este e-mail.`,
  html: `<p>Seu código para entrar no Treino é</p>
<p style="font-size:28px;font-weight:700;letter-spacing:4px;margin:16px 0">${code}</p>
<p>Ele vale por 10 minutos. Se não foi você que pediu, ignore este e-mail.</p>`,
});

export function resendMailer(apiKey: string, from: string): Mailer {
  const resend = new Resend(apiKey);
  return {
    async sendCode(to, code) {
      const { error } = await resend.emails.send({ from, to, ...codeMail(code) });
      if (error) throw new Error(`Resend: ${error.name}: ${error.message}`);
    },
  };
}

// Local work without a key: the code goes to the log.
export const logMailer: Mailer = {
  async sendCode(to, code) {
    console.log(`[mail] code for ${to}: ${code}`);
  },
};
