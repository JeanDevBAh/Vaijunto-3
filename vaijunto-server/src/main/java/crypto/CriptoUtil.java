package crypto;

import java.nio.charset.StandardCharsets;
import java.security.Key;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;

public class CriptoUtil {

    //Gera hash SHA-256 em hexadecimal
    public static String aplicarSha256(String input){
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder hexString = new StringBuilder();
            for (byte b : hash){
                String hex = Integer.toHexString(0xff & b);
                if (hex.length()==1) hexString.append('0');
                hexString.append(hex);
            }
            return hexString.toString();
        } catch(Exception e) {
            throw new RuntimeException("Erro ao calcular SHA-256", e);
        }
    }

    //gera um par de chaves ECDSA para usuarios ou empresas
    public static KeyPair gerarParDeChaves(){
        try{
            KeyPairGenerator keyGen = KeyPairGenerator.getInstance("EC");
            keyGen.initialize(256, new SecureRandom());
            return keyGen.genKeyPair();
        } catch (Exception e){
            throw new RuntimeException("Erro ao gerar par de chaves", e);
        }
    }

    //Assina um texto com chave privada
    public static String assinar(String dados, PrivateKey chavePrivada) {
        try {
            Signature ecdsaSign = Signature.getInstance("SHA256withECDSA");
            ecdsaSign.initSign(chavePrivada);
            ecdsaSign.update(dados.getBytes(StandardCharsets.UTF_8));
            byte[] signature = ecdsaSign.sign();
            return Base64.getEncoder().encodeToString(signature);
        } catch (Exception e) {
            throw new RuntimeException("Erro ao assinar dados", e);
        }
    }

    //Verifica se a assinatura pertence à chave publica informada
    public static boolean verificarAssnatura(String dados, String assinaturaBase64, PublicKey chavePublica){
        try {
            Signature ecdsaVerify = Signature.getInstance("SHA256withECDSA");
            ecdsaVerify.initVerify(chavePublica);
            ecdsaVerify.update(dados.getBytes(StandardCharsets.UTF_8));
            byte[] signatureBytes = Base64.getDecoder().decode(assinaturaBase64);
            return ecdsaVerify.verify(signatureBytes);
        } catch (Exception e) {
            return false;
        }
    }

    //Converter chaves para String(Base64) e vice-versa(para trafegar no JSON)
    public static String chaveParaString(Key key){
        return Base64.getEncoder().encodeToString(key.getEncoded());
    }

    public static PublicKey stringParaChavePublica(String chave64){
        try {
            byte[] bytes = Base64.getDecoder().decode(chave64);
            X509EncodedKeySpec spec = new X509EncodedKeySpec(bytes);
            KeyFactory kf = KeyFactory.getInstance("EC");
            return kf.generatePublic(spec);
        } catch (Exception e) {
            throw new RuntimeException("Chave publica invalida", e);
        }
    }

    public static PrivateKey stringParaChavePrivada(String chave64){
        try {
            byte[] bytes = Base64.getDecoder().decode(chave64);
            PKCS8EncodedKeySpec spec = new PKCS8EncodedKeySpec(bytes);
            KeyFactory kf = KeyFactory.getInstance("EC");
            return kf.generatePrivate(spec);
        } catch (Exception e) {
            throw new RuntimeException("Chave privada invalida", e);
        }
    }

    // Gera um par de chaves ECDSA determinístico a partir de uma semente (ex: UUID do usuário)
    // Garante que após o replay do WAL o usuário recupere exatamente a mesma carteira na blockchain
    public static KeyPair gerarParDeChavesDeterministico(String semente) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] seedBytes = digest.digest(semente.getBytes(StandardCharsets.UTF_8));
            SecureRandom random = SecureRandom.getInstance("SHA1PRNG");
            random.setSeed(seedBytes);

            KeyPairGenerator keyGen = KeyPairGenerator.getInstance("EC");
            keyGen.initialize(256, random);
            return keyGen.generateKeyPair();
        } catch (Exception e) {
            throw new RuntimeException("Erro ao gerar par de chaves determinístico", e);
        }
    }
    
}
