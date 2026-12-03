import tempfile
import unittest
import zipfile
from pathlib import Path
from audit_core import audit, coupling_errors

class ArtifactGateTest(unittest.TestCase):
    def test_coupling_gate_reports_host_references_in_neutral_modules(self):
        with tempfile.TemporaryDirectory() as directory:
            root=Path(directory)
            scene=root/'scene/src/main/java/dev/spm/core/scene/Leak.java'
            scene.parent.mkdir(parents=True)
            scene.write_text('import org.joml.Vector3f;\n'
                             'class Leak { net.minecraft.client.Minecraft value; }\n'
                             '// net.minecraft mention in a comment is not a reference\n',
                             encoding='utf-8')
            runtime=root/'runtime/src/main/java/dev/spm/core/runtime/Foreign.java'
            runtime.parent.mkdir(parents=True)
            runtime.write_text('import io.netty.buffer.ByteBuf;\nimport java.util.List;\nclass Foreign {}\n',
                               encoding='utf-8')
            found=coupling_errors(root)
            self.assertIn('org.joml. -> scene/src/main/java/dev/spm/core/scene/Leak.java:1',found)
            self.assertIn('net.minecraft. -> scene/src/main/java/dev/spm/core/scene/Leak.java:2',found)
            self.assertIn('io.netty.buffer.ByteBuf -> runtime/src/main/java/dev/spm/core/runtime/Foreign.java:1 (unregistered import)',found)
            self.assertEqual(3,len(found),found)

    def test_coupling_gate_stays_silent_on_clean_modules(self):
        with tempfile.TemporaryDirectory() as directory:
            root=Path(directory)
            api=root/'api/src/main/java/dev/spm/core/api/Clean.java'
            api.parent.mkdir(parents=True)
            api.write_text('import java.util.List;\nimport dev.spm.core.api.ModelDocument;\nclass Clean { List<String> names; }\n',
                           encoding='utf-8')
            self.assertEqual([],coupling_errors(root))

    def test_coupling_gate_rejects_host_constants_in_module_bytecode(self):
        with tempfile.TemporaryDirectory() as directory:
            root=Path(directory)
            jar=root/'api/build/libs/api.jar';jar.parent.mkdir(parents=True)
            with zipfile.ZipFile(jar,'w') as out:
                out.writestr('Leak.class',bytes.fromhex('cafebabe0000003d')+b'org/joml/Matrix4f')
                out.writestr('META-INF/spm-core/LICENSE','Apache-2.0')
                out.writestr('META-INF/spm-core/NOTICE','SPM Core')
            self.assertTrue(any('coupling constant org/joml/' in x for x in audit(root)['errors']))

    def test_rejects_api_leak_and_old_runtime_constant(self):
        with tempfile.TemporaryDirectory() as directory:
            root=Path(directory)
            source=root/'api/src/main/java/dev/spm/core/api/Leak.java'
            source.parent.mkdir(parents=True)
            source.write_text('import org.joml.Matrix4f;\nclass Leak {}',encoding='utf-8')
            jar=root/'api/build/libs/api.jar';jar.parent.mkdir(parents=True)
            with zipfile.ZipFile(jar,'w') as out:
                out.writestr('Leak.class',bytes.fromhex('cafebabe0000003d')+b'com/ysm/parser/Old')
            errors=audit(root)['errors']
            self.assertTrue(any('non-JDK' in x for x in errors))
            self.assertTrue(any('old-runtime constant' in x for x in errors))
            self.assertTrue(any('missing bundled license' in x for x in errors))

    def test_accepts_java17_header_and_notices_but_requires_each_product_jar(self):
        with tempfile.TemporaryDirectory() as directory:
            root=Path(directory);jar=root/'api/build/libs/api.jar';jar.parent.mkdir(parents=True)
            with zipfile.ZipFile(jar,'w') as out:
                out.writestr('Okay.class',bytes.fromhex('cafebabe0000003d'))
                out.writestr('META-INF/spm-core/LICENSE','Apache-2.0')
                out.writestr('META-INF/spm-core/NOTICE','SPM Core')
            self.assertEqual([],audit(root)['errors'])
            self.assertTrue(any('runtime jar missing' in x for x in audit(root,True)['errors']))

if __name__=='__main__':unittest.main()
