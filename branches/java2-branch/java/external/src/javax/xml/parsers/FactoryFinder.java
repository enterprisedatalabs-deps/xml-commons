/*
 * The Apache Software License, Version 1.1
 *
 *
 * Copyright (c) 2001 The Apache Software Foundation.  All rights 
 * reserved.
 *
 * Redistribution and use in source and binary forms, with or without
 * modification, are permitted provided that the following conditions
 * are met:
 *
 * 1. Redistributions of source code must retain the above copyright
 *    notice, this list of conditions and the following disclaimer. 
 *
 * 2. Redistributions in binary form must reproduce the above copyright
 *    notice, this list of conditions and the following disclaimer in
 *    the documentation and/or other materials provided with the
 *    distribution.
 *
 * 3. The end-user documentation included with the redistribution,
 *    if any, must include the following acknowledgment:  
 *       "This product includes software developed by the
 *        Apache Software Foundation (http://www.apache.org/)."
 *    Alternately, this acknowledgment may appear in the software itself,
 *    if and wherever such third-party acknowledgments normally appear.
 *
 * 4. The name "Apache Software Foundation" must not be used to endorse or
 *    promote products derived from this software without prior written
 *    permission. For written permission, please contact apache@apache.org.
 *
 * 5. Products derived from this software may not be called "Apache",
 *    nor may "Apache" appear in their name, without prior written
 *    permission of the Apache Software Foundation.
 *
 * THIS SOFTWARE IS PROVIDED ``AS IS'' AND ANY EXPRESSED OR IMPLIED
 * WARRANTIES, INCLUDING, BUT NOT LIMITED TO, THE IMPLIED WARRANTIES
 * OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR PURPOSE ARE
 * DISCLAIMED.  IN NO EVENT SHALL THE APACHE SOFTWARE FOUNDATION OR
 * ITS CONTRIBUTORS BE LIABLE FOR ANY DIRECT, INDIRECT, INCIDENTAL,
 * SPECIAL, EXEMPLARY, OR CONSEQUENTIAL DAMAGES (INCLUDING, BUT NOT
 * LIMITED TO, PROCUREMENT OF SUBSTITUTE GOODS OR SERVICES; LOSS OF
 * USE, DATA, OR PROFITS; OR BUSINESS INTERRUPTION) HOWEVER CAUSED AND
 * ON ANY THEORY OF LIABILITY, WHETHER IN CONTRACT, STRICT LIABILITY,
 * OR TORT (INCLUDING NEGLIGENCE OR OTHERWISE) ARISING IN ANY WAY OUT
 * OF THE USE OF THIS SOFTWARE, EVEN IF ADVISED OF THE POSSIBILITY OF
 * SUCH DAMAGE.
 * ====================================================================
 *
 * This software consists of voluntary contributions made by many
 * individuals on behalf of the Apache Software Foundation and was
 * originally based on software copyright (c) 1999-2001, Sun Microsystems,
 * Inc., http://www.sun.com.  For more information on the Apache Software
 * Foundation, please see <http://www.apache.org/>.
 */

package javax.xml.parsers;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.InputStream;
import java.io.IOException;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.security.AccessController;
import java.security.PrivilegedAction;
import java.security.PrivilegedExceptionAction;
import java.util.Properties;

import java.lang.reflect.Method;
import java.lang.reflect.InvocationTargetException;

/**
 * This class is duplicated for each JAXP subpackage so keep it in sync.
 * It is package private and therefore is not exposed as part of the JAXP
 * API.
 *
 * This code is designed to implement the JAXP 1.1 spec pluggability
 * feature and is designed to both compile and run on JDK version 1.1 and
 * later.  The code also runs both as part of an unbundled jar file and
 * when bundled as part of the JDK.  Note: due to the complexities of
 * invoking Java 2 security methods via reflection, this code will only
 * compile and run on Java 2 so as of 1may02 this file is on a
 * "java2-branch".
 */
class FactoryFinder {
    /** Controls debugging output to stderr */
    private static boolean debug;

    // Define system property "jaxp.debug" to get output
    static {
        try {
            debug = AccessController.doPrivileged(
                new GetPropertyAction("jaxp.debug")) != null;
        } catch (SecurityException se) {
            debug = false;
        }
    }

    private static void dPrint(String msg) {
        if (debug) {
            System.err.println("JAXP: " + msg);
        }
    }

    /**
     * Figure out which ClassLoader to use.  For JDK 1.2 and later use
     * the context ClassLoader.  This allows the same code to run when
     * bundled as part of J2SE or installed as an optional package as well
     * as on the application classpath.
     *
     * @return  The appropriate ClassLoader or null, which means to use the
     *          "system" ClassLoader.
     */           
    private static ClassLoader findClassLoader()
        throws ConfigurationError
    {
        Method m = null;

        try {
            m = Thread.class.getMethod("getContextClassLoader", null);
        } catch (NoSuchMethodException e) {
            // Assume that we are running JDK 1.1, use the current ClassLoader
            dPrint("assuming JDK 1.1");
            return FactoryFinder.class.getClassLoader();
        }

        try {
            return (ClassLoader) m.invoke(Thread.currentThread(), null);
        } catch (IllegalAccessException e) {
            // assert(false)
            throw new ConfigurationError("Unexpected IllegalAccessException",
                                         e);
        } catch (InvocationTargetException e) {
            // assert(e.getTargetException() instanceof SecurityException)
            throw new ConfigurationError("Unexpected InvocationTargetException",
                                         e);
        }
    }

    /**
     * Create an instance of a class using the specified ClassLoader
     */
    private static Object newInstance(String className,
                                      ClassLoader classLoader)
        throws ConfigurationError
    {
        // assert(className != null);
        try {
            Class spiClass;
            if (classLoader == null) {
                spiClass = Class.forName(className);
            } else {
                spiClass = classLoader.loadClass(className);
            }
            Object instance = spiClass.newInstance();
            dPrint("created new instance of " + spiClass);
            return instance;
        } catch (ClassNotFoundException x) {
            throw new ConfigurationError(
                "Provider " + className + " not found", x);
        } catch (Exception x) {
            throw new ConfigurationError(
                "Provider " + className + " could not be instantiated: " + x,
                x);
        }
    }

    /**
     * Main entry point.  Finds and creates a new instance of a concrete
     * factory implementation in the specified order as stated in the JAXP
     * spec.  This code attempts to find a factory implementation in
     * serveral locations.  If one fails, the next one is tried.  To be
     * more robust, this occurs even if a SecurityException is thrown, but
     * perhaps it may be better to propogate the SecurityException instead,
     * so SecurityException-s are not masked.
     *
     * @return A new instance of the concrete factory class, never null
     *
     * @param factoryId
     *        Name of the factory to find, same as a property name
     *
     * @param fallbackClassName
     *        Implementation class name, if nothing else is found.  Use
     *        null to mean not to use a fallback.
     *
     * @throws FactoryFinder.ConfigurationError
     *         If a factory instance cannot be returned
     *
     * Package private so this code can be shared.
     */
    static Object find(String factoryId, String fallbackClassName)
        throws ConfigurationError
    {
        final ClassLoader classLoader = findClassLoader();

        dPrint("find factoryId=" + factoryId);

        // Use the system property first
        try {
            String systemProp = (String)
                AccessController.doPrivileged(new GetPropertyAction(factoryId));
            if (systemProp != null) {
                dPrint("found system property, value=" + systemProp);
                return newInstance(systemProp, classLoader);
            }
        } catch (SecurityException se) {
            // Ignore and continue w/ next location
        }

        // Try to read from $java.home/lib/jaxp.properties
        try {
            String javah = (String)AccessController.doPrivileged(
                new GetPropertyAction("java.home"));
            String configFile = javah + File.separator +
                "lib" + File.separator + "jaxp.properties";
            final File f = new File(configFile);
            FileInputStream fis = (FileInputStream)
                AccessController.doPrivileged(new PrivilegedExceptionAction() {
                    public Object run() throws FileNotFoundException {
                        return new FileInputStream(f);
                    }
                });
            Properties props = new Properties();
            props.load(fis);
            String factoryClassName = props.getProperty(factoryId);
            if (factoryClassName != null) {
                dPrint("found in jaxp.properties, value=" + factoryClassName);
                return newInstance(factoryClassName, classLoader);
            }
        } catch (Exception x) {
            // assert(x instanceof FileNotFoundException
            //        || x instanceof SecurityException)
            // In both cases, ignore and continue w/ next location
        }

        // Try to find service provider in CLASSPATH
        final String serviceId = "META-INF/services/" + factoryId;
        InputStream is = (InputStream)
            AccessController.doPrivileged(new PrivilegedAction() {
                public Object run() {
                    InputStream ris;
                    if (classLoader == null) {
                        ris = ClassLoader.getSystemResourceAsStream(serviceId);
                    } else {
                        ris = classLoader.getResourceAsStream(serviceId);
                    }
                    return ris;
                }
            });

        if (is != null) {
            dPrint("found resource=" + serviceId);

            // Read the service provider name in UTF-8 as specified in
            // the jar spec.  Unfortunately this fails in Microsoft
            // VJ++, which does not implement the UTF-8
            // encoding. Theoretically, we should simply let it fail in
            // that case, since the JVM is obviously broken if it
            // doesn't support such a basic standard.  But since there
            // are still some users attempting to use VJ++ for
            // development, we have dropped in a fallback which makes a
            // second attempt using the platform's default encoding. In
            // VJ++ this is apparently ASCII, which is a subset of
            // UTF-8... and since the strings we'll be reading here are
            // also primarily limited to the 7-bit ASCII range (at
            // least, in English versions), this should work well
            // enough to keep us on the air until we're ready to
            // officially decommit from VJ++. [Edited comment from
            // jkesselm]
            BufferedReader rd;
            try {
                rd = new BufferedReader(new InputStreamReader(is, "UTF-8"));
            } catch (java.io.UnsupportedEncodingException e) {
                rd = new BufferedReader(new InputStreamReader(is));
            }
        
            String factoryClassName = null;
            try {
                factoryClassName = rd.readLine();
                rd.close();
            } catch (IOException x) {
                // Ignore and continue w/ next location
            }

            if (factoryClassName != null &&
                ! "".equals(factoryClassName)) {
                dPrint("found in resource, value="
                       + factoryClassName);
                return newInstance(factoryClassName, classLoader);
            }
        }

        if (fallbackClassName == null) {
            throw new ConfigurationError(
                "Provider for " + factoryId + " cannot be found", null);
        }

        dPrint("using fallback, value=" + fallbackClassName);
        return newInstance(fallbackClassName, classLoader);
    }

    static class ConfigurationError extends Error {
        private Exception exception;

        /**
         * Construct a new instance with the specified detail string and
         * exception.
         */
        ConfigurationError(String msg, Exception x) {
            super(msg);
            this.exception = x;
        }

        Exception getException() {
            return exception;
        }
    }

    private static class GetPropertyAction implements PrivilegedAction {
        private String property;
        private String value;

        public GetPropertyAction(String prop) {
            property = prop;
        }

        public Object run() {
            value = System.getProperty(property);
            return value;
        }

        public String getValue() {
            return value;
        }
    }
}
