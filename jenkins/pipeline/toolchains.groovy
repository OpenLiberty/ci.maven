// Selects the JDK of the combination and writes the Maven toolchains file.
// Loaded by jenkins/buildPipeline.groovy.

// Sets env.JAVA_HOME and env.JAVA_BIN to the JDK of config.javaVersion and installs ~/.m2/toolchains.xml.
def configure(Map config) {

    def prefix =
        config.platform == 'windows'
            ? 'windows-jdk'
            : 'jdk'

    def jdk8 =
        tool(type: 'jdk', name: "${prefix}8")

    def jdk11 =
        tool(type: 'jdk', name: "${prefix}11")

    def jdk25 =
        tool(type: 'jdk', name: "${prefix}25")

    def jdks = [
        '8' : jdk8,
        '11': jdk11,
        '25': jdk25
    ]

    env.JAVA_HOME =
        jdks[config.javaVersion]

    env.JAVA_BIN =
        isUnix()
            ? "${env.JAVA_HOME}/bin"
            : "${env.JAVA_HOME}\\bin"

    writeFile(
        file: 'toolchains.xml',
        text: """<?xml version="1.0" encoding="UTF-8"?>
<toolchains>

  <toolchain>
    <type>jdk</type>
    <provides><version>8</version></provides>
    <configuration>
      <jdkHome>${jdk8}</jdkHome>
    </configuration>
  </toolchain>

  <toolchain>
    <type>jdk</type>
    <provides><version>11</version></provides>
    <configuration>
      <jdkHome>${jdk11}</jdkHome>
    </configuration>
  </toolchain>

  <toolchain>
    <type>jdk</type>
    <provides><version>25</version></provides>
    <configuration>
      <jdkHome>${jdk25}</jdkHome>
    </configuration>
  </toolchain>

</toolchains>
"""
    )

    if (isUnix()) {

        sh '''
            mkdir -p $HOME/.m2
            cp toolchains.xml $HOME/.m2/toolchains.xml
        '''

    } else {

        bat '''
            if not exist "%USERPROFILE%\\.m2" (
                mkdir "%USERPROFILE%\\.m2"
            )

            copy /Y toolchains.xml "%USERPROFILE%\\.m2\\toolchains.xml"
        '''
    }
}

return this
