import { OAuth2Client } from 'google-auth-library';

export interface GoogleIdentity {
  subject: string;
  email: string;
  name: string | undefined;
}

export type VerifyGoogle = (idToken: string) => Promise<GoogleIdentity | undefined>;

// An ID token from Credential Manager (the app) or from /login (the web). Its audience is the
// web client either way: the Android app asks for a token for the web client id.
export function googleVerifier(webClientId: string): VerifyGoogle {
  const client = new OAuth2Client();
  return async (idToken) => {
    try {
      const ticket = await client.verifyIdToken({ idToken, audience: webClientId });
      const payload = ticket.getPayload();
      if (!payload?.sub || !payload.email || payload.email_verified !== true) return undefined;
      return { subject: payload.sub, email: payload.email, name: payload.name };
    } catch {
      return undefined;
    }
  };
}
