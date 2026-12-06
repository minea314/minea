#!/usr/bin/env python3
"""Run pure-Java control, audio, parser, IPC, character and startup checks."""
import argparse
from pathlib import Path
import shutil
import subprocess

root = Path(__file__).resolve().parents[1]
parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('--ecj', type=Path, help='Eclipse Java compiler JAR when javac is unavailable')
args = parser.parse_args()
output = root / 'build' / 'checks'
if output.exists():
    shutil.rmtree(output)
output.mkdir(parents=True, exist_ok=True)
src = root / 'app' / 'src' / 'main' / 'java' / 'com' / 'minelab' / 'foldtone'
sources = [
    src / 'ControlModel.java',
    src / 'SynthCore.java',
    src / 'SamsungAngleParser.java',
    src / 'CharacterMotion.java',
    src / 'FoldAngleState.java',
    src / 'UnfoldPromptPolicy.java',
    src / 'PortraitRotationPolicy.java',
    root / 'tests' / 'ControlModelTest.java',
    root / 'tests' / 'SynthCoreCheck.java',
    root / 'tests' / 'SynthGlideTest.java',
    root / 'tests' / 'SamsungAngleLogTest.java',
    root / 'tests' / 'CharacterMotionTest.java',
    root / 'tests' / 'FoldAngleStateTest.java',
    root / 'tests' / 'UnfoldPromptPolicyTest.java',
    root / 'tests' / 'PortraitRotationPolicyTest.java',
]
if args.ecj:
    command = ['java', '-jar', str(args.ecj), '-8', '-encoding', 'UTF-8', '-d', str(output)]
elif shutil.which('javac'):
    command = ['javac', '-source', '8', '-target', '8', '-encoding', 'UTF-8', '-d', str(output)]
else:
    parser.error('Install a JDK with javac, or pass --ecj /absolute/path/ecj.jar')
subprocess.run(command + [str(p) for p in sources], check=True)
subprocess.run(['java', '-cp', str(output), 'com.minelab.foldtone.ControlModelTest'], check=True)
subprocess.run(['java', '-cp', str(output), 'SynthCoreCheck'], check=True)
subprocess.run(['java', '-cp', str(output), 'SynthGlideTest'], check=True)
subprocess.run(['java', '-cp', str(output), 'SamsungAngleLogTest'], check=True)
subprocess.run(['java', '-cp', str(output), 'CharacterMotionTest'], check=True)
subprocess.run(['java', '-cp', str(output), 'FoldAngleStateTest'], check=True)
subprocess.run(['java', '-cp', str(output), 'com.minelab.foldtone.UnfoldPromptPolicyTest'], check=True)
subprocess.run(['java', '-cp', str(output), 'com.minelab.foldtone.PortraitRotationPolicyTest'], check=True)
