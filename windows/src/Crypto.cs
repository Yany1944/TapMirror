using System;
using System.Security.Cryptography;
using System.Text;

namespace TapMirror
{
    /// <summary>
    /// Pairing (ECDH P-256, both sides show a 6-digit code to compare) and sealed messages
    /// (AES-256-CBC, then HMAC-SHA256 over IV and ciphertext). See docs/protocol.md.
    /// </summary>
    static class Crypto
    {
        // BCRYPT_ECDH_PUBLIC_P256_MAGIC ("ECK1") and the coordinate size (32), as CNG wants a public key blob
        static readonly byte[] BlobHead = { 0x45, 0x43, 0x4B, 0x31, 0x20, 0, 0, 0 };

        public class Pairing
        {
            public ECDiffieHellmanCng Ecdh;
            public byte[] Pub; // X and Y, 64 bytes
        }

        public class Keys
        {
            public byte[] Enc, Mac;
        }

        public static Pairing NewPairing()
        {
            var e = new ECDiffieHellmanCng(256)
            {
                // the shared secret is SHA-256 of the raw ECDH result, same as on the phone
                KeyDerivationFunction = ECDiffieHellmanKeyDerivationFunction.Hash,
                HashAlgorithm = CngAlgorithm.Sha256,
            };
            byte[] blob = e.PublicKey.ToByteArray();
            var pub = new byte[64];
            Buffer.BlockCopy(blob, 8, pub, 0, 64);
            return new Pairing { Ecdh = e, Pub = pub };
        }

        /// <summary>The shared secret, or null if the phone's key isn't a valid P-256 point.</summary>
        public static byte[] Secret(Pairing p, byte[] phonePub)
        {
            if (phonePub == null || phonePub.Length != 64) return null;
            var blob = new byte[72];
            Buffer.BlockCopy(BlobHead, 0, blob, 0, 8);
            Buffer.BlockCopy(phonePub, 0, blob, 8, 64);
            try
            {
                using (var k = CngKey.Import(blob, CngKeyBlobFormat.EccPublicBlob))
                    return p.Ecdh.DeriveKeyMaterial(k);
            }
            catch (CryptographicException) { return null; }
        }

        /// <summary>What the phone sends first: binds it to its key before it sees the PC's (see docs/protocol.md).</summary>
        public static string Commit(byte[] phonePub, byte[] nonce)
        {
            byte[] label = Encoding.ASCII.GetBytes("TapMirror commit");
            var all = new byte[label.Length + phonePub.Length + nonce.Length];
            Buffer.BlockCopy(label, 0, all, 0, label.Length);
            Buffer.BlockCopy(phonePub, 0, all, label.Length, phonePub.Length);
            Buffer.BlockCopy(nonce, 0, all, label.Length + phonePub.Length, nonce.Length);
            using (var sha = SHA256.Create()) return B64(sha.ComputeHash(all));
        }

        /// <summary>The code both screens show. It only means something because the phone committed to its key first.</summary>
        public static string Code(byte[] phonePub, byte[] pcPub)
        {
            using (var sha = SHA256.Create())
            {
                byte[] label = Encoding.ASCII.GetBytes("TapMirror pair");
                var all = new byte[label.Length + 128];
                Buffer.BlockCopy(label, 0, all, 0, label.Length);
                Buffer.BlockCopy(phonePub, 0, all, label.Length, 64);
                Buffer.BlockCopy(pcPub, 0, all, label.Length + 64, 64);
                byte[] h = sha.ComputeHash(all);
                uint v = ((uint)h[0] << 24) | ((uint)h[1] << 16) | ((uint)h[2] << 8) | h[3];
                return (v % 1000000).ToString("D6");
            }
        }

        public static Keys Derive(byte[] secret)
        {
            using (var h = new HMACSHA256(secret))
                return new Keys
                {
                    Enc = h.ComputeHash(Encoding.ASCII.GetBytes("enc")),
                    Mac = h.ComputeHash(Encoding.ASCII.GetBytes("mac")),
                };
        }

        public static byte[] Seal(Keys k, byte[] plain)
        {
            using (var aes = Aes.Create())
            {
                aes.Key = k.Enc;
                aes.GenerateIV();
                aes.Mode = CipherMode.CBC;
                aes.Padding = PaddingMode.PKCS7;
                byte[] ct;
                using (var enc = aes.CreateEncryptor()) ct = enc.TransformFinalBlock(plain, 0, plain.Length);
                var outp = new byte[16 + ct.Length + 32];
                Buffer.BlockCopy(aes.IV, 0, outp, 0, 16);
                Buffer.BlockCopy(ct, 0, outp, 16, ct.Length);
                using (var h = new HMACSHA256(k.Mac))
                    Buffer.BlockCopy(h.ComputeHash(outp, 0, 16 + ct.Length), 0, outp, 16 + ct.Length, 32);
                return outp;
            }
        }

        /// <summary>The plain bytes, or null if the data was changed or sealed with another key.</summary>
        public static byte[] Open(Keys k, byte[] data)
        {
            if (data == null || data.Length < 16 + 16 + 32 || (data.Length - 48) % 16 != 0) return null;
            int ctLen = data.Length - 48;
            byte[] mac;
            using (var h = new HMACSHA256(k.Mac)) mac = h.ComputeHash(data, 0, 16 + ctLen);
            int diff = 0;
            for (int i = 0; i < 32; i++) diff |= mac[i] ^ data[16 + ctLen + i];
            if (diff != 0) return null;
            using (var aes = Aes.Create())
            {
                aes.Key = k.Enc;
                var iv = new byte[16];
                Buffer.BlockCopy(data, 0, iv, 0, 16);
                aes.IV = iv;
                aes.Mode = CipherMode.CBC;
                aes.Padding = PaddingMode.PKCS7;
                try
                {
                    using (var dec = aes.CreateDecryptor()) return dec.TransformFinalBlock(data, 16, ctLen);
                }
                catch (CryptographicException) { return null; }
            }
        }

        public static string B64(byte[] b)
        {
            return Convert.ToBase64String(b).TrimEnd('=').Replace('+', '-').Replace('/', '_');
        }

        public static byte[] UnB64(string s)
        {
            try
            {
                s = s.Replace('-', '+').Replace('_', '/');
                switch (s.Length % 4) { case 2: s += "=="; break; case 3: s += "="; break; }
                return Convert.FromBase64String(s);
            }
            catch (FormatException) { return null; }
        }

        public static string RandomHex(int bytes)
        {
            var b = new byte[bytes];
            using (var rng = RandomNumberGenerator.Create()) rng.GetBytes(b);
            return BitConverter.ToString(b).Replace("-", "").ToLowerInvariant();
        }
    }
}
