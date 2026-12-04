package ca.uwaterloo.watform.alloymodel;

public class SMBase {
  protected Boolean createSM = true;

  public SMBase() {}

  protected SMBase(SMBase other) {
    this.createSM = other.createSM;
  }
}
