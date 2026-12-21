package net.wasdev.wlp.maven.test.app;

import static org.junit.Assert.*;
import static java.util.Optional.ofNullable;

import java.net.Socket;
import org.junit.Test;

/**
 * 
 * Web application test case
 * 
 */

public class SkipServerTestIT {

    private String host = "localhost";
    private Integer port = Integer.valueOf(ofNullable(System.getenv("default_http_port")).orElse("9080"));

    @Test
    public void testWAR() throws Exception {
        assertFalse(serverListening(host, port));
    }
    
    private static boolean serverListening(String host, int port)
    {
        Socket s = null;
        try
        {
            s = new Socket(host, port);
            return true;
        }
        catch (Exception e)
        {
            return false;
        }
        finally
        {
            if(s != null)
                try {s.close();}
                catch(Exception e){}
        }
    }
}
